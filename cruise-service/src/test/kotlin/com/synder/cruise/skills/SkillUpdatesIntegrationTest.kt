package com.synder.cruise.skills

import com.fasterxml.jackson.databind.JsonNode
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.integration.OutboundAddressPolicy
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.skills.GitHubOnDisk.Companion.skillText
import com.synder.cruise.skills.domain.PhaseSkillMapping
import com.synder.cruise.skills.domain.SkillMode
import com.synder.cruise.skills.repository.ProjectPhaseSkillRepository
import com.synder.cruise.skills.repository.SkillRepository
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
import java.nio.file.Files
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
 * Check for updates and an update read before it applies: the newest commit of each collection's source, what an update
 * would add, remove and keep — and which phases would lose a skill — and an update of exactly the commit read. Acme is
 * managed by Bea; Dana is a member with Web. "GitHub" is git repositories on disk. The application context is
 * WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class SkillUpdatesIntegrationTest {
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

    @Autowired lateinit var skills: SkillRepository

    @Autowired lateinit var mappings: ProjectPhaseSkillRepository

    @Autowired lateinit var dataSource: DataSource

    @TempDir lateinit var repos: File

    @TempDir lateinit var githubRoot: File

    private val boss = "skill-updates-boss@acme.example"
    private val dev = "skill-updates-dev@acme.example"
    private val people = listOf(boss, dev)

    private lateinit var fixture: TenancyFixture
    private lateinit var cloneAddress: (GitHubSkillRepository) -> String
    private lateinit var exempt: (UUID) -> Boolean
    private var reposBasePath: String? = null
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val api by lazy { SkillsApi({ "http://localhost:${environment.getRequiredProperty("local.server.port")}" }, tokens, users) }
    private val github by lazy { GitHubOnDisk(githubRoot) }

    private val acme get() = fixture.acme.id!!
    private val web get() = fixture.acmeWeb.projectId!!
    private val library get() = File(repos, ".projects/.org-$acme/.cruise-skills")

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "skill-updates")
        ReadyClaude.ready(organizations, settingsRows, fixture.acme)
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(boss), acme, manager = true)
        join.join(user(dev), acme, projects = mapOf(web to setOf(Roles.DEVELOPER)))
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
    fun `a check reads the newest commit of each collection fetched from a source, and says which it could not read`() {
        val installedAt = github.gstack()
        val gstack = install("https://github.com/garrytan/gstack", "gstack")
        github.repository("notes", mapOf("notes/SKILL.md" to skillText("notes")))
        val notes = install("https://github.com/acme/notes", "notes")
        val archive = api.upload(boss, "/api/org/skills/collections/archive", ZipFixture().file("own/SKILL.md", skillText("own")).bytes(), "own.zip")
        assertThat(archive.statusCode()).describedAs(archive.body()).isEqualTo(201)
        assertThat(collection(gstack).path("newestCommit").asText()).describedAs("an install reads its source's newest commit").isEqualTo(installedAt)
        val newer = github.commit("gstack", add = mapOf("careful/SKILL.md" to skillText("careful")))
        File(githubRoot, "notes").deleteRecursively()

        val checked = call(boss, "POST", "/api/org/skills/collections/check")

        assertThat(checked.statusCode()).describedAs(checked.body()).isEqualTo(200)
        val byId = checked.json().path("collections").associateBy { it.path("id").asText() }
        assertThat(byId.getValue(gstack).path("newestCommit").asText()).isEqualTo(newer)
        assertThat(byId.getValue(gstack).path("sourceRef").asText()).describedAs("nothing is installed").isEqualTo(installedAt)
        assertThat(byId.getValue(gstack).path("checkedAt").isNull).isFalse()
        val problems = checked.json().path("checkProblems")
        assertThat(problems.map { it.path("collectionId").asText() }).describedAs("an archive has no source to read").containsExactly(notes)
        assertThat(problems.single().path("reason").asText()).startsWith("https://github.com/acme/notes could not be read")
        assertThat(skills.findByCollectionId(UUID.fromString(gstack)).map { it.name }).doesNotContain("careful")
        assertThat(call(boss, "GET", "/api/org/skills").json().path("checkProblems").size()).describedAs("the library alone says none").isZero()

        val developer = call(dev, "POST", "/api/org/skills/collections/check")
        assertThat(developer.statusCode()).isEqualTo(403)
        assertThat(developer.json().path("code").asText()).isEqualTo(SkillRefusal.NOT_MANAGER)
    }

    @Test
    fun `an update's preview says what it adds, removes and keeps and which phases lose a skill, and changes nothing`() {
        val first = github.gstack()
        val id = install("https://github.com/garrytan/gstack", "gstack", """[{"skill":"investigate","suggestedPhases":["RESEARCH"]}]""")
        val rows = skills.findByCollectionId(UUID.fromString(id)).associateBy { it.name }
        mappings.replace(
            acme,
            web,
            listOf(
                PhaseSkillMapping(DeliveryPhase.RESEARCH, rows.getValue("investigate").id!!, SkillMode.REQUIRE),
                PhaseSkillMapping(DeliveryPhase.IMPLEMENT, rows.getValue("qa").id!!, SkillMode.OFFER),
            ),
        )
        val revision = Files.readSymbolicLink(File(library, id).toPath()).toString()
        val second =
            github.commit(
                "gstack",
                add = mapOf("skills/investigate/SKILL.md" to skillText("investigate"), "careful/SKILL.md" to skillText("careful")),
                remove = listOf("investigate", "qa"),
            )

        val preview = call(boss, "POST", "/api/org/skills/collections/$id/update/preview")

        assertThat(preview.statusCode()).describedAs(preview.body()).isEqualTo(200)
        val read = preview.json()
        assertThat(read.path("commit").asText()).isEqualTo(second)
        assertThat(read.path("added").map { it.asText() }).containsExactly("careful")
        assertThat(read.path("removed").map { it.asText() }).containsExactly("qa")
        assertThat(read.path("kept").map { it.asText() }).containsExactly("investigate", "plain")
        assertThat(read.path("losing").map { Triple(it.path("project").asText(), it.path("phase").asText(), it.path("skill").asText()) })
            .containsExactly(Triple("Web", "IMPLEMENT", "qa"))
        assertThat(read.path("skills").map { it.path("name").asText() }).containsExactly("careful", "investigate", "plain")
        val investigate = read.path("skills").single { it.path("name").asText() == "investigate" }
        assertThat(investigate.path("path").asText()).isEqualTo("skills/investigate")
        assertThat(investigate.path("suggestedPhases").map { it.asText() }).containsExactly("RESEARCH")
        assertThat(read.path("sizeBytes").asLong()).isPositive()
        assertThat(read.path("roomProblem").isNull).isTrue()
        assertThat(collection(id).path("sourceRef").asText()).describedAs("nothing changed").isEqualTo(first)
        assertThat(Files.readSymbolicLink(File(library, id).toPath()).toString()).isEqualTo(revision)
        assertThat(mappings.findMapped(web).map { it.name }).containsExactlyInAnyOrder("investigate", "qa")
        assertThat(call(dev, "POST", "/api/org/skills/collections/$id/update/preview").statusCode()).isEqualTo(403)
    }

    /** What is installed is what was looked at: an update asks for the commit its preview read, and the source must still hold it. */
    @Test
    fun `an update applies the commit its preview read, and is refused once the source has moved on or with no commit`() {
        github.gstack()
        val id = install("https://github.com/garrytan/gstack", "gstack")
        val read = github.commit("gstack", add = mapOf("careful/SKILL.md" to skillText("careful")))
        val moved = github.commit("gstack", add = mapOf("later/SKILL.md" to skillText("later")))

        val stale = call(boss, "POST", "/api/org/skills/collections/$id/update", """{"ref":"$read"}""")
        val none = call(boss, "POST", "/api/org/skills/collections/$id/update")

        assertThat(stale.statusCode()).describedAs(stale.body()).isEqualTo(409)
        assertThat(stale.json().path("code").asText()).isEqualTo(SkillRefusal.SOURCE_CHANGED)
        assertThat(
            stale.json().path("message").asText(),
        ).startsWith("The collection stays as it was: https://github.com/garrytan/gstack has a newer commit")
        assertThat(none.statusCode()).isEqualTo(400)
        assertThat(none.json().path("code").asText()).isEqualTo(SkillRefusal.NO_REF)
        assertThat(collection(id).path("error").isNull).describedAs("a stale read is no failure of the collection").isTrue()
        assertThat(collection(id).path("skills").map { it.path("name").asText() }).doesNotContain("careful")

        val updated = call(boss, "POST", "/api/org/skills/collections/$id/update", """{"ref":"$moved"}""")

        assertThat(updated.statusCode()).describedAs(updated.body()).isEqualTo(200)
        assertThat(updated.json().path("sourceRef").asText()).isEqualTo(moved)
        assertThat(updated.json().path("newestCommit").asText()).isEqualTo(moved)
        assertThat(updated.json().path("skills").map { it.path("name").asText() }).contains("careful", "later")
    }

    @Test
    fun `an archive's update preview reads the fixed archive uploaded, and has no commit`() {
        val first = ZipFixture().file("release-notes/SKILL.md", skillText("release-notes")).file("draft/SKILL.md", skillText("draft")).bytes()
        val id =
            api
                .upload(boss, "/api/org/skills/collections/archive", first, "skills.zip")
                .json()
                .path("id")
                .asText()
        val fixed = ZipFixture().file("release-notes/SKILL.md", skillText("release-notes")).file("summary/SKILL.md", skillText("summary")).bytes()

        val preview = api.upload(boss, "/api/org/skills/collections/$id/update/preview", fixed, "fixed.zip")

        assertThat(preview.statusCode()).describedAs(preview.body()).isEqualTo(200)
        assertThat(preview.json().path("commit").isNull).isTrue()
        assertThat(preview.json().path("added").map { it.asText() }).containsExactly("summary")
        assertThat(preview.json().path("removed").map { it.asText() }).containsExactly("draft")
        assertThat(preview.json().path("kept").map { it.asText() }).containsExactly("release-notes")
        assertThat(collection(id).path("sourceUrl").asText()).describedAs("nothing changed").isEqualTo("skills.zip")
        val noFile = call(boss, "POST", "/api/org/skills/collections/$id/update/preview")
        assertThat(noFile.statusCode()).isEqualTo(409)
        assertThat(noFile.json().path("code").asText()).isEqualTo(SkillRefusal.NO_SOURCE)
    }

    /** Installs [url] as [name], with [marks]; the collection's id. */
    private fun install(
        url: String,
        name: String,
        marks: String = "[]",
    ): String {
        val installed = call(boss, "POST", "/api/org/skills/collections", """{"url":"$url","name":"$name","marks":$marks}""")
        assertThat(installed.statusCode()).describedAs(installed.body()).isEqualTo(201)
        return installed.json().path("id").asText()
    }

    private fun collection(id: String): JsonNode =
        call(boss, "GET", "/api/org/skills").json().path("collections").single { it.path("id").asText() == id }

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
