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
import com.synder.cruise.skills.domain.PhaseSkillMapping
import com.synder.cruise.skills.domain.SkillCollection
import com.synder.cruise.skills.domain.SkillMode
import com.synder.cruise.skills.domain.SkillSourceType
import com.synder.cruise.skills.domain.SkillStatus
import com.synder.cruise.skills.repository.ProjectPhaseSkillRepository
import com.synder.cruise.skills.repository.SkillCollectionRepository
import com.synder.cruise.skills.repository.SkillRepository
import com.synder.cruise.skills.service.GitHubSkillRepository
import com.synder.cruise.skills.service.SkillFetcher
import com.synder.cruise.skills.service.SkillRefusal
import com.synder.cruise.skills.service.SkillScanner
import com.synder.cruise.skills.service.ZipFixture
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import com.synder.cruise.tenancy.service.TenantRefusal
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
 * The organization's Skills page end to end, on a real port with access tokens. Acme (web, api) is managed by Bea; Dana is
 * a member with web as a DEVELOPER; Ada is a platform admin in Acme who manages nothing — so none of its skills; Otto is
 * Globex's. The repositories' base is a temporary directory, and "GitHub" is a git repository on disk: what the portal
 * clones a repository from is pointed at it, and the two organizations' git may reach it.
 *
 * The application context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class OrgSkillsIntegrationTest {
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

    @Autowired lateinit var collections: SkillCollectionRepository

    @Autowired lateinit var mappings: ProjectPhaseSkillRepository

    @Autowired lateinit var dataSource: DataSource

    @TempDir lateinit var repos: File

    @TempDir lateinit var githubRoot: File

    private val boss = "skills-boss@acme.example"
    private val dev = "skills-dev@acme.example"
    private val admin = "skills-admin@acme.example"
    private val outsider = "skills-outsider@acme.example"
    private val loner = "skills-loner@acme.example"
    private val people = listOf(boss, dev, admin, outsider, loner)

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
    private val staging get() = File(repos, ".projects/.org-$acme/.staging")

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "org-skills")
        ReadyClaude.ready(organizations, settingsRows, fixture.acme)
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(boss), acme, manager = true)
        join.join(user(dev), acme, projects = mapOf(web to setOf(Roles.DEVELOPER)))
        join.join(user(admin, Roles.ADMIN), acme)
        join.join(user(outsider), fixture.globex.id!!, manager = true)
        user(loner)
        reposBasePath = jdbc.queryForObject("SELECT value FROM settings WHERE key = ? AND org_id IS NULL", String::class.java, REPOS)
        pointTheRepositoriesAt(repos.absolutePath)
        cloneAddress = fetcher.cloneAddress
        fetcher.cloneAddress = { github.addressOf(it.repo) }
        exempt = addresses.exempt
        addresses.exempt = { it == fixture.acme.id || it == fixture.globex.id }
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
    fun `a manager installs a public repository's skills at the commit read, marked as asked, and the organization's managers list them`() {
        val head = github.gstack()
        val marks = """[{"skill":"investigate","suggestedPhases":["RESEARCH","implement"]},{"skill":"QA","needsTests":true}]"""

        val installed = call(boss, "POST", "/api/org/skills/collections", """{"url":"https://github.com/garrytan/gstack","marks":$marks}""")

        assertThat(installed.statusCode()).describedAs(installed.body()).isEqualTo(201)
        val collection = installed.json()
        assertThat(collection.path("name").asText()).isEqualTo("gstack")
        assertThat(collection.path("sourceType").asText()).isEqualTo("GITHUB")
        assertThat(collection.path("sourceUrl").asText()).isEqualTo("https://github.com/garrytan/gstack")
        assertThat(collection.path("sourceRef").asText()).isEqualTo(head)
        assertThat(collection.path("status").asText()).isEqualTo("READY")
        assertThat(collection.path("needsSetup").asBoolean()).isTrue()
        assertThat(collection.path("installedBy").asText()).isEqualTo(boss)
        val byName = collection.path("skills").associateBy { it.path("name").asText() }
        assertThat(byName.keys).containsExactly("investigate", "plain", "qa")
        assertThat(byName.getValue("investigate").path("status").asText()).isEqualTo("READY")
        assertThat(byName.getValue("investigate").path("suggestedPhases").map { it.asText() }).containsExactly("RESEARCH", "IMPLEMENT")
        assertThat(byName.getValue("investigate").path("needsTests").asBoolean()).isFalse()
        assertThat(byName.getValue("qa").path("needsTests").asBoolean()).isTrue()
        assertThat(byName.getValue("qa").path("suggestedPhases").size()).isZero()
        assertThat(byName.getValue("qa").path("hasScripts").asBoolean()).isTrue()
        assertThat(byName.getValue("plain").path("status").asText()).isEqualTo("FAILED")
        assertThat(byName.getValue("plain").path("error").asText()).isEqualTo(SkillScanner.NO_DESCRIPTION)
        assertThat(byName.getValue("plain").path("suggestedPhases").size()).describedAs("a skill not marked gets none").isZero()

        val id = collection.path("id").asText()
        val link = File(library, id).toPath()
        assertThat(Files.isSymbolicLink(link)).isTrue()
        assertThat(Files.readSymbolicLink(link).toString()).startsWith("$id.")
        assertThat(File(library, "$id/investigate/SKILL.md")).exists()
        assertThat(File(library, "$id/.git")).doesNotExist()
        assertThat(staging.list().orEmpty()).isEmpty()

        val listed = call(boss, "GET", "/api/org/skills")
        assertThat(listed.statusCode()).isEqualTo(200)
        assertThat(listed.json().path("collections").map { it.path("name").asText() }).containsExactly("gstack")
        assertThat(call(outsider, "GET", "/api/org/skills").json().path("collections").size()).describedAs("Globex has none").isZero()
        // The list names the organization's projects and who installed what: its managers' to see, as its other pages.
        val developer = call(dev, "GET", "/api/org/skills")
        assertThat(developer.statusCode()).isEqualTo(403)
        assertThat(developer.json().path("code").asText()).isEqualTo(SkillRefusal.NOT_MANAGER)
    }

    @Test
    fun `installing is a manager's, and a refusal says why`() {
        github.gstack()
        github.repository("empty", mapOf("README.md" to "# Nothing here\n"))

        val developer = call(dev, "POST", "/api/org/skills/collections", """{"url":"https://github.com/garrytan/gstack"}""")
        assertThat(developer.statusCode()).isEqualTo(403)
        assertThat(developer.json().path("code").asText()).isEqualTo(SkillRefusal.NOT_MANAGER)

        val address = call(boss, "POST", "/api/org/skills/collections", """{"url":"https://gitlab.com/garrytan/gstack"}""")
        assertThat(address.statusCode()).isEqualTo(400)
        assertThat(address.json().path("code").asText()).isEqualTo(SkillRefusal.BAD_ADDRESS)

        // A platform admin who is a plain member of the organization manages none of its skills, as none of its other pages.
        for ((method, path) in listOf(
            "GET" to "/api/org/skills",
            "POST" to "/api/org/skills/collections",
            "POST" to "/api/org/skills/collections/check",
        )) {
            val admin = call(admin, method, path, """{"url":"https://github.com/garrytan/gstack"}""".takeIf { method == "POST" })
            assertThat(admin.statusCode()).describedAs("$method $path by a platform admin in the organization").isEqualTo(403)
            assertThat(admin.json().path("code").asText()).isEqualTo(SkillRefusal.NOT_MANAGER)
        }
        assertThat(call(boss, "POST", "/api/org/skills/collections", """{"url":"https://github.com/garrytan/gstack"}""").statusCode()).isEqualTo(201)
        val again = call(boss, "POST", "/api/org/skills/collections", """{"url":"https://github.com/garrytan/gstack.git","name":"GSTACK"}""")
        assertThat(again.statusCode()).isEqualTo(409)
        assertThat(again.json().path("code").asText()).isEqualTo(SkillRefusal.NAME_TAKEN)

        val empty = call(boss, "POST", "/api/org/skills/collections", """{"url":"https://github.com/acme/empty"}""")
        assertThat(empty.statusCode()).isEqualTo(422)
        assertThat(empty.json().path("code").asText()).isEqualTo(SkillRefusal.INSTALL_FAILED)
        assertThat(empty.json().path("message").asText()).contains("holds no SKILL.md")
        assertThat(call(boss, "GET", "/api/org/skills").json().path("collections").map { it.path("name").asText() }).containsExactly("gstack")
        assertThat(staging.list().orEmpty()).isEmpty()
        assertThat(library.list().orEmpty().filterNot { it.startsWith(installedId()) }).isEmpty()

        // A person in no organization is turned away before any endpoint runs.
        val nobody = call(loner, "GET", "/api/org/skills")
        assertThat(nobody.statusCode()).isEqualTo(403)
        assertThat(nobody.json().path("code").asText()).isEqualTo(TenantRefusal.NOT_A_MEMBER)
    }

    /** A manager looks at what a repository or an archive holds before installing it; nothing is installed meanwhile. */
    @Test
    fun `a preview reads a repository or an archive as an install would, and installs nothing`() {
        val head = github.gstack()

        val read = call(boss, "POST", "/api/org/skills/collections/preview", """{"url":"https://github.com/garrytan/gstack"}""")

        assertThat(read.statusCode()).describedAs(read.body()).isEqualTo(200)
        assertThat(read.json().path("name").asText()).isEqualTo("gstack")
        assertThat(read.json().path("sourceRef").asText()).isEqualTo(head)
        assertThat(read.json().path("needsSetup").asBoolean()).isTrue()
        val byName = read.json().path("skills").associateBy { it.path("name").asText() }
        assertThat(byName.keys).containsExactly("investigate", "plain", "qa")
        assertThat(byName.getValue("qa").path("hasScripts").asBoolean()).isTrue()
        assertThat(byName.getValue("plain").path("status").asText()).isEqualTo("FAILED")
        // Nothing is marked yet: the marks are the organization's own, given at install or later.
        assertThat(byName.values.map { it.path("needsTests").asBoolean() }).containsOnly(false)
        assertThat(byName.values.map { it.path("suggestedPhases").size() }).containsOnly(0)
        val archive =
            upload(
                boss,
                "/api/org/skills/collections/archive/preview",
                ZipFixture().file("notes/SKILL.md", GitHubOnDisk.skillText("notes")).bytes(),
                "own.zip",
                null,
            )
        assertThat(archive.statusCode()).describedAs(archive.body()).isEqualTo(200)
        assertThat(archive.json().path("name").asText()).isEqualTo("Your own")
        assertThat(archive.json().path("skills").map { it.path("name").asText() }).containsExactly("notes")
        assertThat(call(boss, "GET", "/api/org/skills").json().path("collections").size()).isZero()
        assertThat(library.list().orEmpty()).isEmpty()
        assertThat(staging.list().orEmpty()).isEmpty()

        val developer = call(dev, "POST", "/api/org/skills/collections/preview", """{"url":"https://github.com/garrytan/gstack"}""")
        assertThat(developer.statusCode()).isEqualTo(403)
        val empty = call(boss, "POST", "/api/org/skills/collections/preview", """{"url":"https://github.com/acme/gone"}""")
        assertThat(empty.statusCode()).isEqualTo(422)
        assertThat(empty.json().path("code").asText()).isEqualTo(SkillRefusal.READ_FAILED)
    }

    /** What was looked at is what is installed: a repository that moved on since its preview is not installed. */
    @Test
    fun `an install at the commit a preview read is refused once the repository has moved on`() {
        val read = github.gstack()
        github.commit("gstack", add = mapOf("careful/SKILL.md" to GitHubOnDisk.skillText("careful")))

        val moved = call(boss, "POST", "/api/org/skills/collections", """{"url":"https://github.com/garrytan/gstack","ref":"$read"}""")

        assertThat(moved.statusCode()).describedAs(moved.body()).isEqualTo(409)
        assertThat(moved.json().path("code").asText()).isEqualTo(SkillRefusal.SOURCE_CHANGED)
        assertThat(call(boss, "GET", "/api/org/skills").json().path("collections").size()).isZero()
        assertThat(library.list().orEmpty()).isEmpty()
        val newest =
            call(
                boss,
                "POST",
                "/api/org/skills/collections/preview",
                """{"url":"https://github.com/garrytan/gstack"}""",
            ).json().path("sourceRef").asText()
        val installed = call(boss, "POST", "/api/org/skills/collections", """{"url":"https://github.com/garrytan/gstack","ref":"$newest"}""")
        assertThat(installed.statusCode()).describedAs(installed.body()).isEqualTo(201)
        assertThat(installed.json().path("skills").map { it.path("name").asText() }).contains("careful")
    }

    /**
     * A collection is for the projects its managers choose: chosen at install or later, and a project it is no longer for
     * loses its phases' uses of the collection's skills.
     */
    @Test
    fun `a collection is for the projects its managers choose, and a project it leaves loses its skills`() {
        github.gstack()
        val api = fixture.acmeApi.projectId!!

        val installed =
            call(
                boss,
                "POST",
                "/api/org/skills/collections",
                """{"url":"https://github.com/garrytan/gstack","allProjects":false,"projectIds":["$web"]}""",
            )

        assertThat(installed.statusCode()).describedAs(installed.body()).isEqualTo(201)
        assertThat(installed.json().path("allProjects").asBoolean()).isFalse()
        assertThat(installed.json().path("projects").map { it.path("name").asText() }).containsExactly("Web")
        val id = installed.json().path("id").asText()
        val investigate = skills.findByCollectionId(UUID.fromString(id)).single { it.name == "investigate" }.id!!
        mappings.replace(acme, web, listOf(PhaseSkillMapping(DeliveryPhase.RESEARCH, investigate, SkillMode.OFFER)))

        val all = call(boss, "PUT", "/api/org/skills/collections/$id/projects", """{"allProjects":true}""")
        assertThat(all.statusCode()).describedAs(all.body()).isEqualTo(200)
        assertThat(all.json().path("allProjects").asBoolean()).isTrue()
        assertThat(all.json().path("projects").size()).isZero()
        mappings.replace(acme, api, listOf(PhaseSkillMapping(DeliveryPhase.PLAN, investigate, SkillMode.OFFER)))

        val narrowed = call(boss, "PUT", "/api/org/skills/collections/$id/projects", """{"allProjects":false,"projectIds":["$api"]}""")

        assertThat(narrowed.statusCode()).describedAs(narrowed.body()).isEqualTo(200)
        assertThat(narrowed.json().path("projects").map { it.path("name").asText() }).containsExactly("API")
        assertThat(mappings.findMapped(web)).describedAs("Web lost the collection's skills").isEmpty()
        assertThat(mappings.findMapped(api).map { it.name }).containsExactly("investigate")
        val stranger =
            call(boss, "PUT", "/api/org/skills/collections/$id/projects", """{"allProjects":false,"projectIds":["${fixture.globexWeb.projectId}"]}""")
        assertThat(stranger.statusCode()).isEqualTo(400)
        assertThat(stranger.json().path("code").asText()).isEqualTo(SkillRefusal.UNKNOWN_PROJECT)
        val developer = call(dev, "PUT", "/api/org/skills/collections/$id/projects", """{"allProjects":true}""")
        assertThat(developer.statusCode()).isEqualTo(403)
        assertThat(
            call(boss, "GET", "/api/org/skills")
                .json()
                .path("collections")
                .single()
                .path("allProjects")
                .asBoolean(),
        ).isFalse()
    }

    /** The organization's skills together take a room of their own at most; a collection that does not fit is not installed. */
    @Test
    fun `skills that do not fit the organization's room are read but not installed, saying how much is taken`() {
        github.gstack()
        val first = call(boss, "POST", "/api/org/skills/collections", """{"url":"https://github.com/garrytan/gstack","name":"first"}""")
        assertThat(first.statusCode()).describedAs(first.body()).isEqualTo(201)
        val size = first.json().path("sizeBytes").asLong()
        assertThat(size).isPositive()
        val library = call(boss, "GET", "/api/org/skills").json()
        assertThat(library.path("usedBytes").asLong()).isEqualTo(size)
        assertThat(library.path("roomBytes").asLong()).isEqualTo(1024L * 1024 * 1024)
        // As though the first collection took the room but a byte.
        jdbc.update("UPDATE skill_collections SET size_bytes = ? WHERE org_id = ?", 1024L * 1024 * 1024 - 1, acme)

        val read = call(boss, "POST", "/api/org/skills/collections/preview", """{"url":"https://github.com/garrytan/gstack"}""")
        val second = call(boss, "POST", "/api/org/skills/collections", """{"url":"https://github.com/garrytan/gstack","name":"second"}""")

        assertThat(read.json().path("roomProblem").asText()).contains("more than the 1 GB an organization's skills may take together")
        assertThat(second.statusCode()).isEqualTo(422)
        assertThat(second.json().path("message").asText()).startsWith("Nothing was installed. It takes ").contains("1024 MB")
        assertThat(call(boss, "GET", "/api/org/skills").json().path("collections").map { it.path("name").asText() }).containsExactly("first")
    }

    /**
     * An upload is read only once its sender is found to manage the organization's skills: a body nobody could read — a part
     * opened and never closed — is refused for who sent it, not for what it holds.
     */
    @Test
    fun `an upload is read only once its sender is found to manage the organization's skills`() {
        for (path in listOf("archive", "archive/preview", "${UUID.randomUUID()}/update", "${UUID.randomUUID()}/update/preview")) {
            val refused = api.unreadable(dev, "/api/org/skills/collections/$path")

            assertThat(refused.statusCode()).describedAs("$path: ${refused.body()}").isEqualTo(403)
            assertThat(refused.json().path("code").asText()).isEqualTo(SkillRefusal.NOT_MANAGER)
        }
    }

    @Test
    fun `an update swaps the files, keeps the phases of the skills still there and drops the others`() {
        val first = github.gstack()
        val id = call(boss, "POST", "/api/org/skills/collections", """{"url":"https://github.com/garrytan/gstack"}""").json().path("id").asText()
        val before = skills.findByCollectionId(UUID.fromString(id)).associateBy { it.name }
        mappings.replace(
            acme,
            web,
            listOf(
                PhaseSkillMapping(DeliveryPhase.RESEARCH, before.getValue("investigate").id!!, SkillMode.REQUIRE),
                PhaseSkillMapping(DeliveryPhase.IMPLEMENT, before.getValue("qa").id!!, SkillMode.OFFER),
            ),
        )
        val oldRevision = Files.readSymbolicLink(File(library, id).toPath()).toString()
        // investigate moves into a folder of its own, qa goes, careful comes.
        val second =
            github.commit(
                "gstack",
                add =
                    mapOf(
                        "skills/investigate/SKILL.md" to GitHubOnDisk.skillText("investigate"),
                        "careful/SKILL.md" to GitHubOnDisk.skillText("careful"),
                    ),
                remove = listOf("investigate", "qa"),
            )

        val updated = call(boss, "POST", "/api/org/skills/collections/$id/update", """{"ref":"$second"}""")

        assertThat(updated.statusCode()).describedAs(updated.body()).isEqualTo(200)
        assertThat(updated.json().path("sourceRef").asText()).isEqualTo(second).isNotEqualTo(first)
        val byName = updated.json().path("skills").associateBy { it.path("name").asText() }
        assertThat(byName.keys).containsExactly("careful", "investigate", "plain")
        assertThat(byName.getValue("investigate").path("id").asText()).isEqualTo(before.getValue("investigate").id.toString())
        assertThat(byName.getValue("investigate").path("path").asText()).isEqualTo("skills/investigate")
        assertThat(byName.getValue("investigate").path("phases").map { it.path("project").asText() to it.path("phase").asText() })
            .containsExactly("Web" to "RESEARCH")
        assertThat(mappings.findMapped(web).map { it.name to it.phase }).containsExactly("investigate" to DeliveryPhase.RESEARCH)
        assertThat(File(library, "$id/skills/investigate/SKILL.md")).exists()
        assertThat(File(library, oldRevision)).describedAs("no session runs on the revision before: it goes").doesNotExist()
        assertThat(staging.list().orEmpty()).isEmpty()
    }

    @Test
    fun `a failed update leaves the collection as it was, with the reason on it`() {
        val head = github.gstack()
        val id = call(boss, "POST", "/api/org/skills/collections", """{"url":"https://github.com/garrytan/gstack"}""").json().path("id").asText()
        fetcher.cloneAddress = { github.addressOf("gone") }

        val failed = call(boss, "POST", "/api/org/skills/collections/$id/update", """{"ref":"$head"}""")

        assertThat(failed.statusCode()).isEqualTo(422)
        assertThat(failed.json().path("code").asText()).isEqualTo(SkillRefusal.UPDATE_FAILED)
        val collection = call(boss, "GET", "/api/org/skills").json().path("collections").single()
        assertThat(collection.path("status").asText()).isEqualTo("READY")
        assertThat(collection.path("error").asText()).contains("could not be cloned")
        assertThat(collection.path("updatedAt").isNull).describedAs("only an update that worked dates the collection").isTrue()
        assertThat(collection.path("skills").map { it.path("name").asText() }).containsExactly("investigate", "plain", "qa")
        assertThat(File(library, "$id/investigate/SKILL.md")).exists()
    }

    @Test
    fun `an archive installs as the organization's own, is updated with a fixed one and removed with its phases`() {
        val first =
            ZipFixture()
                .file("release-notes/SKILL.md", GitHubOnDisk.skillText("release-notes"))
                .executable("release-notes/bin/notes", "#!/bin/sh\n")
                .file("draft/SKILL.md", "---\nname: draft\n---\n")
                .bytes()

        val installed = upload(boss, "/api/org/skills/collections/archive", first, "skills.zip", name = null)

        assertThat(installed.statusCode()).describedAs(installed.body()).isEqualTo(201)
        val id = installed.json().path("id").asText()
        assertThat(installed.json().path("name").asText()).isEqualTo("Your own")
        assertThat(installed.json().path("sourceType").asText()).isEqualTo("ARCHIVE")
        assertThat(installed.json().path("sourceUrl").asText()).isEqualTo("skills.zip")
        val notes = installed.json().path("skills").first { it.path("name").asText() == "release-notes" }
        assertThat(notes.path("status").asText()).isEqualTo("READY")
        assertThat(notes.path("hasScripts").asBoolean()).isTrue()
        assertThat(
            installed
                .json()
                .path("skills")
                .first { it.path("name").asText() == "draft" }
                .path("status")
                .asText(),
        ).isEqualTo("FAILED")
        mappings.replace(acme, web, listOf(PhaseSkillMapping(DeliveryPhase.REVIEW, UUID.fromString(notes.path("id").asText()), SkillMode.OFFER)))

        val noFile = call(boss, "POST", "/api/org/skills/collections/$id/update")
        assertThat(noFile.statusCode()).isEqualTo(409)
        assertThat(noFile.json().path("code").asText()).isEqualTo(SkillRefusal.NO_SOURCE)

        val fixed =
            ZipFixture()
                .file(
                    "release-notes/SKILL.md",
                    GitHubOnDisk.skillText("release-notes"),
                ).file("draft/SKILL.md", GitHubOnDisk.skillText("draft"))
                .bytes()
        val updated = upload(boss, "/api/org/skills/collections/$id/update", fixed, "fixed.zip", name = null)
        assertThat(updated.statusCode()).describedAs(updated.body()).isEqualTo(200)
        assertThat(updated.json().path("skills").map { it.path("status").asText() }).containsOnly("READY")
        assertThat(updated.json().path("sourceUrl").asText()).isEqualTo("fixed.zip")
        assertThat(mappings.findMapped(web).map { it.name }).containsExactly("release-notes")

        assertThat(upload(dev, "/api/org/skills/collections/archive", fixed, "mine.zip", name = "Mine").statusCode()).isEqualTo(403)
        assertThat(call(dev, "DELETE", "/api/org/skills/collections/$id").statusCode()).isEqualTo(403)

        assertThat(call(boss, "DELETE", "/api/org/skills/collections/$id").statusCode()).isEqualTo(204)
        assertThat(call(boss, "GET", "/api/org/skills").json().path("collections").size()).isZero()
        assertThat(mappings.findMapped(web)).isEmpty()
        assertThat(library.list().orEmpty()).isEmpty()
        assertThat(call(boss, "DELETE", "/api/org/skills/collections/$id").json().path("code").asText()).isEqualTo(SkillRefusal.NOT_FOUND)
    }

    /** Every read of the library lists every collection: an organization holds fifty at most. */
    @Test
    fun `an organization holds fifty collections at most, and a preview or an install past them is refused`() {
        github.gstack()
        collections.saveAll(
            (1..50).map {
                SkillCollection(
                    id = UUID.randomUUID(),
                    orgId = acme,
                    name = "kept-$it",
                    sourceType = SkillSourceType.ARCHIVE,
                    sourceUrl = "kept-$it.zip",
                    status = SkillStatus.READY,
                    installedBy = boss,
                )
            },
        )

        val read = call(boss, "POST", "/api/org/skills/collections/preview", """{"url":"https://github.com/garrytan/gstack"}""")
        val installed = call(boss, "POST", "/api/org/skills/collections", """{"url":"https://github.com/garrytan/gstack"}""")

        val past = "The organization holds 50 collections of skills: an organization holds 50 at most. Remove a collection first"
        assertThat(read.statusCode()).isEqualTo(422)
        assertThat(read.json().path("message").asText()).isEqualTo("The skills could not be read. $past")
        assertThat(installed.statusCode()).isEqualTo(422)
        assertThat(installed.json().path("message").asText()).isEqualTo("Nothing was installed. $past")
    }

    /**
     * The archive form names a collection's projects in one part, comma-separated — or a part each — and a JSON list may hold
     * a null, which names none; and a NUL a SKILL.md's front matter spells is dropped, not answered as a name taken.
     */
    @Test
    fun `projects come in one part or many, a null names none, and a NUL in a SKILL md installs without it`() {
        val apiProject = fixture.acmeApi.projectId!!
        val archive = ZipFixture().file("notes/SKILL.md", "---\nname: notes\ndescription: \"Takes\\0 notes.\"\n---\n").bytes()

        val installed = uploadArchive(archive, "first.zip", listOf("allProjects" to "false", "projectIds" to "$web, $apiProject"))

        assertThat(installed.statusCode()).describedAs(installed.body()).isEqualTo(201)
        assertThat(installed.json().path("projects").map { it.path("name").asText() }).containsExactly("API", "Web")
        assertThat(
            installed
                .json()
                .path("skills")
                .single()
                .path("description")
                .asText(),
        ).isEqualTo("Takes notes.")
        val parts =
            uploadArchive(
                archive,
                "second.zip",
                listOf(
                    "name" to "Second",
                    "allProjects" to "false",
                    "projectIds" to "$web",
                    "projectIds" to "$apiProject",
                ),
            )
        assertThat(parts.json().path("projects").size()).isEqualTo(2)
        val id = installed.json().path("id").asText()
        val shared = call(boss, "PUT", "/api/org/skills/collections/$id/projects", """{"allProjects":false,"projectIds":[null,"$web"]}""")
        assertThat(shared.statusCode()).describedAs(shared.body()).isEqualTo(200)
        assertThat(shared.json().path("projects").map { it.path("name").asText() }).containsExactly("Web")
    }

    private fun uploadArchive(
        archive: ByteArray,
        fileName: String,
        parts: List<Pair<String, String>>,
    ): HttpResponse<String> = api.upload(boss, "/api/org/skills/collections/archive", archive, fileName, parts)

    private fun installedId(): String =
        call(boss, "GET", "/api/org/skills")
            .json()
            .path("collections")
            .first()
            .path("id")
            .asText()

    // ── HTTP ──────────────────────────────────────────────────────────────────────

    private fun user(
        email: String,
        vararg extra: String,
    ): User =
        users.save(
            User(
                email = email,
                authProvider = AuthProvider.GOOGLE,
                emailVerifiedAt = Instant.now(),
                roles = (listOf(Roles.USER) + extra).map { requireNotNull(roles.findByName(it)) }.toMutableSet(),
            ),
        )

    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> = api.call(email, method, path, body)

    private fun upload(
        email: String,
        path: String,
        bytes: ByteArray,
        fileName: String,
        name: String?,
    ): HttpResponse<String> = api.upload(email, path, bytes, fileName, listOfNotNull(name?.let { "name" to it }))

    private fun HttpResponse<String>.json(): JsonNode = api.json(this)

    private fun pointTheRepositoriesAt(path: String?) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL", path, REPOS)
        settings.evict()
    }

    private companion object {
        const val REPOS = DeliverySettingKeys.REPOS_BASE_PATH
    }
}
