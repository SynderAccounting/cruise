package com.synder.cruise.skills

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.engine.EngineId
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
import com.synder.cruise.skills.service.NewTaskSkillPhases
import com.synder.cruise.skills.service.ProjectMappedSkills
import com.synder.cruise.skills.service.SkillDirectories
import com.synder.cruise.skills.service.SkillRefusal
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
 * A project's skills per phase over HTTP, what its sessions and a new task of it get, and what a task's log says of them.
 * Acme's web: Lea is its Lead, Dev a Developer; Acme's library has gstack (investigate, plan-eng-review, review, and broken,
 * which failed), its files in place in a temporary repositories' base, and Globex has its own. The application context is
 * WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class ProjectSkillsIntegrationTest {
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

    @Autowired lateinit var newTaskSkills: NewTaskSkillPhases

    @Autowired lateinit var directories: SkillDirectories

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    @TempDir lateinit var repos: File

    private val lead = "project-skills-lead@acme.example"
    private val dev = "project-skills-dev@acme.example"
    private val people = listOf(lead, dev)

    private lateinit var fixture: TenancyFixture
    private lateinit var gstack: Map<String, Skill>
    private lateinit var gstackCollection: SkillCollection
    private lateinit var foreign: Skill
    private var reposBasePath: String? = null
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    private val acme get() = fixture.acme.id!!
    private val web get() = fixture.acmeWeb.projectId!!

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "project-skills")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(lead), acme, projects = mapOf(web to setOf(Roles.LEAD)))
        join.join(user(dev), acme, projects = mapOf(web to setOf(Roles.DEVELOPER)))
        reposBasePath = jdbc.queryForObject("SELECT value FROM settings WHERE key = ? AND org_id IS NULL", String::class.java, REPOS)
        pointTheRepositoriesAt(repos.absolutePath)
        gstackCollection = collection(acme, "gstack", "https://github.com/garrytan/gstack")
        gstack =
            listOf("investigate", "plan-eng-review", "review", "broken").associateWith { name ->
                skill(gstackCollection, name, if (name == "broken") SkillStatus.FAILED else SkillStatus.READY)
            }
        // The organization's managers suggest phases for its skills.
        gstack.getValue("investigate").suggestedPhases = "RESEARCH,IMPLEMENT"
        skills.saveAndFlush(gstack.getValue("investigate"))
        place(gstackCollection, gstack.keys)
        val theirs = collection(fixture.globex.id!!, "theirs", "https://github.com/globex/theirs")
        foreign = skill(theirs, "investigate", SkillStatus.READY)
        place(theirs, setOf("investigate"))
    }

    @AfterEach
    fun tearDown() {
        pointTheRepositoriesAt(reposBasePath)
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", fixture.acme.id, fixture.globex.id)
        people.forEach { email -> jdbc.update("DELETE FROM audit_logs WHERE username = ?", email) }
        fixture.close()
        people.forEach { email -> users.findByEmail(email)?.let(users::delete) }
    }

    @Test
    fun `a Lead maps skills to the phases, and everyone in the project reads the mapping with what each phase runs on`() {
        val body =
            """
            {"phases": {
              "RESEARCH": [{"skillId": "${id("investigate")}", "mode": "REQUIRE"}],
              "PLAN": [{"skillId": "${id("plan-eng-review")}"}],
              "REVIEW": [{"skillId": "${id("review")}", "mode": "OFFER"}, {"skillId": "${id("investigate")}", "mode": "OFFER"}]
            }}
            """.trimIndent()

        val saved = call(lead, "PUT", "/api/project/skills", body)

        assertThat(saved.statusCode()).describedAs(saved.body()).isEqualTo(200)
        val phases = saved.json().path("phases")
        assertThat(phases.fieldNames().asSequence().toList()).containsExactly("RESEARCH", "DESIGN", "PLAN", "IMPLEMENT", "REVIEW")
        val research = phases.path("RESEARCH").single()
        assertThat(research.path("skillId").asText()).isEqualTo(id("investigate"))
        assertThat(research.path("name").asText()).isEqualTo("investigate")
        assertThat(research.path("collection").asText()).isEqualTo("gstack")
        assertThat(research.path("description").asText()).isEqualTo("What investigate does.")
        assertThat(research.path("mode").asText()).isEqualTo("REQUIRE")
        assertThat(research.path("status").asText()).isEqualTo("READY")
        assertThat(
            phases
                .path("PLAN")
                .single()
                .path("mode")
                .asText(),
        ).describedAs("offered unless said").isEqualTo("OFFER")
        assertThat(phases.path("REVIEW").map { it.path("name").asText() }).containsExactly("investigate", "review")
        assertThat(phases.path("DESIGN").size()).isZero()

        val read = call(dev, "GET", "/api/project/skills")
        assertThat(read.statusCode()).isEqualTo(200)
        assertThat(read.json().path("phases")).isEqualTo(phases)
        assertThat(read.json().path("runTests").asBoolean()).isTrue()
        assertThat(
            read
                .json()
                .path("engines")
                .path("IMPLEMENT")
                .asText(),
        ).isEqualTo(EngineId.CLAUDE.id)
        assertThat(read.json().path("rootProject").asBoolean()).isFalse()
        assertThat(read.json().path("canEdit").asBoolean()).isFalse()
        val available = read.json().path("available").associateBy { it.path("name").asText() }
        assertThat(available.keys).containsExactly("broken", "investigate", "plan-eng-review", "review")
        assertThat(available.getValue("broken").path("status").asText()).isEqualTo("FAILED")
        assertThat(available.getValue("investigate").path("suggestedPhases").map { it.asText() }).containsExactly("RESEARCH", "IMPLEMENT")
        assertThat(available.getValue("review").path("suggestedPhases").size()).isZero()
        assertThat(available.getValue("review").path("needsTests").asBoolean()).isFalse()
        assertThat(call(lead, "GET", "/api/project/skills").json().path("canEdit").asBoolean()).isTrue()
    }

    @Test
    fun `a mapping is refused, saying why, for a developer, a phase no session runs, a skill not the organization's or not installed`() {
        fun put(
            who: String,
            phases: String,
        ) = call(who, "PUT", "/api/project/skills", """{"phases": {$phases}}""")

        val developer = put(dev, """"RESEARCH": [{"skillId": "${id("investigate")}"}]""")
        assertThat(developer.statusCode()).isEqualTo(403)
        assertThat(developer.json().path("code").asText()).isEqualTo(SkillRefusal.NOT_PROJECT_EDITOR)

        val qa = put(lead, """"TESTING": [{"skillId": "${id("investigate")}"}]""")
        assertThat(qa.statusCode()).isEqualTo(400)
        assertThat(qa.json().path("code").asText()).isEqualTo(SkillRefusal.BAD_MAPPING)

        val twice = put(lead, """"PLAN": [{"skillId": "${id("review")}"}, {"skillId": "${id("review")}", "mode": "REQUIRE"}]""")
        assertThat(twice.json().path("code").asText()).isEqualTo(SkillRefusal.BAD_MAPPING)

        val theirs = put(lead, """"RESEARCH": [{"skillId": "${foreign.id}"}]""")
        assertThat(theirs.statusCode()).isEqualTo(400)
        assertThat(theirs.json().path("code").asText()).isEqualTo(SkillRefusal.UNKNOWN_SKILL)

        val broken = put(lead, """"RESEARCH": [{"skillId": "${id("broken")}"}]""")
        assertThat(broken.statusCode()).isEqualTo(409)
        assertThat(broken.json().path("code").asText()).isEqualTo(SkillRefusal.SKILL_NOT_READY)
        assertThat(mappings.findMapped(web)).isEmpty()

        // A skill that stopped being installed after it was mapped stays where it is, so the page can save the rest.
        mappings.replace(acme, web, listOf(PhaseSkillMapping(DeliveryPhase.RESEARCH, gstack.getValue("broken").id!!, SkillMode.OFFER)))
        val kept = put(lead, """"RESEARCH": [{"skillId": "${id("broken")}"}, {"skillId": "${id("investigate")}"}]""")
        assertThat(kept.statusCode()).describedAs(kept.body()).isEqualTo(200)
        assertThat(mappings.findMapped(web).map { it.name }).containsExactly("broken", "investigate")
    }

    /** A phase with no list, or a null in one, gives the phase nothing: the rest is saved, not answered with a server error. */
    @Test
    fun `a phase sent with no list, or with a null in its list, gets nothing of it`() {
        val body = """{"phases": {"RESEARCH": null, "PLAN": [null, {"skillId": "${id("plan-eng-review")}"}]}}"""

        val saved = call(lead, "PUT", "/api/project/skills", body)

        assertThat(saved.statusCode()).describedAs(saved.body()).isEqualTo(200)
        assertThat(mappings.findMapped(web).map { it.phase to it.name }).containsExactly(DeliveryPhase.PLAN to "plan-eng-review")
    }

    /** What a phase's prompt lists: the project's mapping for the phase; none for the root project, whose sessions get no organization's skills. */
    @Test
    fun `a phase's prompt gets the project's skills for the phase, and the root project's none`() {
        mappings.replace(
            acme,
            web,
            listOf(
                PhaseSkillMapping(DeliveryPhase.PLAN, gstack.getValue("plan-eng-review").id!!, SkillMode.REQUIRE),
                PhaseSkillMapping(DeliveryPhase.REVIEW, gstack.getValue("review").id!!, SkillMode.OFFER),
            ),
        )

        val plan = TenantContext.run(fixture.acmeWeb) { mappedSkills.forPhase(DeliveryPhase.PLAN) }

        assertThat(plan.map { it.name to it.mode }).containsExactly("plan-eng-review" to SkillMode.REQUIRE)
        assertThat(TenantContext.run(fixture.acmeWeb) { mappedSkills.forPhase(DeliveryPhase.DESIGN) }).isEmpty()
        assertThat(TenantContext.run(fixture.acmeWeb.copy(storageKey = "")) { mappedSkills.forPhase(DeliveryPhase.PLAN) }).isEmpty()
    }

    @Test
    fun `a new task runs its analysis and implementation phases with skills where the project maps some, unless switched off`() {
        mappings.replace(
            acme,
            web,
            listOf(
                PhaseSkillMapping(DeliveryPhase.RESEARCH, gstack.getValue("investigate").id!!, SkillMode.OFFER),
                PhaseSkillMapping(DeliveryPhase.DESIGN, gstack.getValue("broken").id!!, SkillMode.OFFER),
                PhaseSkillMapping(DeliveryPhase.IMPLEMENT, gstack.getValue("investigate").id!!, SkillMode.REQUIRE),
                PhaseSkillMapping(DeliveryPhase.REVIEW, gstack.getValue("review").id!!, SkillMode.OFFER),
            ),
        )

        val on = call(lead, "POST", "/api/delivery/tasks", """{"title":"Partial refunds"}""")

        assertThat(on.statusCode()).describedAs(on.body()).isEqualTo(201)
        assertThat(on.json().path("skillPhases").map { it.asText() }).containsExactly("RESEARCH", "IMPLEMENT")

        val switched =
            call(lead, "PUT", "/api/settings/entries/${DeliverySettingKeys.NEW_TASKS_RUN_WITH_SKILLS}?level=PROJECT", """{"value":"false"}""")
        assertThat(switched.statusCode()).describedAs(switched.body()).isEqualTo(200)
        val off = call(lead, "POST", "/api/delivery/tasks", """{"title":"Full refunds"}""")
        assertThat(off.json().path("skillPhases").size()).isZero()
    }

    /**
     * A collection whose files went missing from the server is shown FAILED on the Skills page; its skills are no session's
     * either — not linked, not listed in a prompt, not turned on for a new task — and no phase can be given one.
     */
    @Test
    fun `a skill whose collection's files are gone is installed for no session, and no phase can be given it`() {
        mappings.replace(acme, web, listOf(PhaseSkillMapping(DeliveryPhase.RESEARCH, gstack.getValue("investigate").id!!, SkillMode.OFFER)))
        assertThat(TenantContext.run(fixture.acmeWeb) { mappedSkills.of(fixture.acmeWeb) }.map { it.name }).containsExactly("investigate")

        File(directories.library(acme), gstackCollection.id.toString()).delete()

        assertThat(TenantContext.run(fixture.acmeWeb) { mappedSkills.of(fixture.acmeWeb) }).isEmpty()
        assertThat(TenantContext.run(fixture.acmeWeb) { mappedSkills.forPhase(DeliveryPhase.RESEARCH) }.map { it.status })
            .containsExactly(SkillStatus.FAILED)
        assertThat(call(lead, "POST", "/api/delivery/tasks", """{"title":"Partial refunds"}""").json().path("skillPhases").size()).isZero()
        val read = call(lead, "GET", "/api/project/skills").json()
        assertThat(
            read
                .path("phases")
                .path("RESEARCH")
                .single()
                .path("status")
                .asText(),
        ).isEqualTo("FAILED")
        assertThat(read.path("available").map { it.path("status").asText() }.distinct()).containsExactly("FAILED")
        val given = call(lead, "PUT", "/api/project/skills", """{"phases": {"PLAN": [{"skillId": "${id("review")}"}]}}""")
        assertThat(given.statusCode()).isEqualTo(409)
        assertThat(given.json().path("code").asText()).isEqualTo(SkillRefusal.SKILL_NOT_READY)
    }

    /** Claude Code can invoke any skill in the project's folder by itself: one built around tests is not there while tests are off. */
    @Test
    fun `a skill built around tests reaches the sessions only while the project's sessions run tests`() {
        val qa = skill(gstackCollection, "qa", SkillStatus.READY, needsTests = true)
        place(gstackCollection, gstack.keys + "qa")
        mappings.replace(
            acme,
            web,
            listOf(
                PhaseSkillMapping(DeliveryPhase.RESEARCH, gstack.getValue("investigate").id!!, SkillMode.OFFER),
                PhaseSkillMapping(DeliveryPhase.IMPLEMENT, qa.id!!, SkillMode.REQUIRE),
            ),
        )
        assertThat(
            TenantContext.run(fixture.acmeWeb) { mappedSkills.of(fixture.acmeWeb) }.map { it.name },
        ).containsExactlyInAnyOrder("investigate", "qa")

        val off = call(lead, "PUT", "/api/settings/entries/${DeliverySettingKeys.RUN_TESTS_IN_SESSIONS}?level=PROJECT", """{"value":"false"}""")
        assertThat(off.statusCode()).describedAs(off.body()).isEqualTo(200)

        assertThat(TenantContext.run(fixture.acmeWeb) { mappedSkills.of(fixture.acmeWeb) }.map { it.name }).containsExactly("investigate")
        assertThat(TenantContext.run(fixture.acmeWeb) { mappedSkills.summaryFor(DeliveryPhase.IMPLEMENT) })
            .isEqualTo("none of the skills the project gives the phase can be used now: its Phases & skills page says why")
        val task = call(lead, "POST", "/api/delivery/tasks", """{"title":"Partial refunds"}""")
        assertThat(task.json().path("skillPhases").map { it.asText() }).containsExactly("RESEARCH")
    }

    /** The task's log says what the phase's prompt lists — or why it lists nothing — rather than that something is listed. */
    @Test
    fun `a task's log says which skills its phase runs with, or why none, and the root project gets none`() {
        mappings.replace(
            acme,
            web,
            listOf(
                PhaseSkillMapping(DeliveryPhase.REVIEW, gstack.getValue("review").id!!, SkillMode.REQUIRE),
                PhaseSkillMapping(DeliveryPhase.REVIEW, gstack.getValue("investigate").id!!, SkillMode.OFFER),
                PhaseSkillMapping(DeliveryPhase.REVIEW, gstack.getValue("broken").id!!, SkillMode.OFFER),
                PhaseSkillMapping(DeliveryPhase.RESEARCH, gstack.getValue("investigate").id!!, SkillMode.OFFER),
            ),
        )
        val root = fixture.acmeWeb.copy(storageKey = "")

        assertThat(
            TenantContext.run(fixture.acmeWeb) { mappedSkills.summaryFor(DeliveryPhase.REVIEW) },
        ).isEqualTo("required review; offered investigate")
        assertThat(
            TenantContext.run(fixture.acmeWeb) { mappedSkills.summaryFor(DeliveryPhase.PLAN) },
        ).isEqualTo("the project gives the phase no skill")
        assertThat(TenantContext.run(root) { mappedSkills.summaryFor(DeliveryPhase.REVIEW) })
            .isEqualTo("the root project's sessions get none of the organization's skills")
        assertThat(TenantContext.run(root) { newTaskSkills.phasesFor(listOf(DeliveryPhase.RESEARCH, DeliveryPhase.IMPLEMENT)) }).isEmpty()
        assertThat(TenantContext.run(fixture.acmeWeb) { newTaskSkills.phasesFor(listOf(DeliveryPhase.RESEARCH, DeliveryPhase.IMPLEMENT)) })
            .containsExactly(DeliveryPhase.RESEARCH)
    }

    /** A collection its managers keep for other projects is not this project's to pick, and its sessions never get it. */
    @Test
    fun `a project picks only the skills of collections that are for it`() {
        val apiOnly = collection(acme, "api-only", "https://github.com/acme/api-only")
        val notes = skill(apiOnly, "release-notes", SkillStatus.READY)
        place(apiOnly, setOf("release-notes"))
        jdbc.update("UPDATE skill_collections SET all_projects = false WHERE id = ?", apiOnly.id)
        jdbc.update("INSERT INTO skill_collection_projects (collection_id, project_id) VALUES (?, ?)", apiOnly.id, fixture.acmeApi.projectId)

        val read = call(lead, "GET", "/api/project/skills").json()
        val refused = call(lead, "PUT", "/api/project/skills", """{"phases": {"REVIEW": [{"skillId": "${notes.id}"}]}}""")

        assertThat(read.path("available").map { it.path("name").asText() }).doesNotContain("release-notes")
        assertThat(refused.statusCode()).isEqualTo(409)
        assertThat(refused.json().path("code").asText()).isEqualTo(SkillRefusal.NOT_FOR_PROJECT)
        // Mapped by hand all the same: the sessions still get none of it.
        mappings.replace(acme, web, listOf(PhaseSkillMapping(DeliveryPhase.REVIEW, notes.id!!, SkillMode.OFFER)))
        assertThat(TenantContext.run(fixture.acmeWeb) { mappedSkills.of(fixture.acmeWeb) }).isEmpty()
    }

    /** Two versions of a collection may sit side by side; a project gives its phases a skill of one name from one of them. */
    @Test
    fun `two collections may hold a skill of one name, and a project's phases get one of them`() {
        val next = collection(acme, "gstack-next", "https://github.com/garrytan/gstack")
        val newer = skill(next, "investigate", SkillStatus.READY)
        place(next, setOf("investigate"))

        val both =
            call(
                lead,
                "PUT",
                "/api/project/skills",
                """{"phases": {"RESEARCH": [{"skillId": "${id("investigate")}"}], "IMPLEMENT": [{"skillId": "${newer.id}"}]}}""",
            )
        val one =
            call(
                lead,
                "PUT",
                "/api/project/skills",
                """{"phases": {"RESEARCH": [{"skillId": "${newer.id}"}], "IMPLEMENT": [{"skillId": "${newer.id}"}]}}""",
            )

        assertThat(both.statusCode()).isEqualTo(400)
        assertThat(both.json().path("code").asText()).isEqualTo(SkillRefusal.BAD_MAPPING)
        assertThat(both.json().path("message").asText()).contains("investigate of gstack and investigate of gstack-next have one name")
        assertThat(one.statusCode()).describedAs(one.body()).isEqualTo(200)
        // Two of one name mapped by hand: the sessions get the first, never two links of one name.
        mappings.replace(
            acme,
            web,
            listOf(
                PhaseSkillMapping(DeliveryPhase.RESEARCH, gstack.getValue("investigate").id!!, SkillMode.OFFER),
                PhaseSkillMapping(DeliveryPhase.IMPLEMENT, newer.id!!, SkillMode.OFFER),
            ),
        )
        assertThat(
            TenantContext
                .run(fixture.acmeWeb) {
                    mappedSkills.of(fixture.acmeWeb)
                }.map { it.skillId },
        ).containsExactly(gstack.getValue("investigate").id)
    }

    private fun id(name: String): String = gstack.getValue(name).id.toString()

    /** [collection]'s files in its organization's library, a folder with a SKILL.md for each of [skills]. */
    private fun place(
        collection: SkillCollection,
        skills: Set<String>,
    ) {
        val library = directories.library(collection.orgId).apply { mkdirs() }.toPath()
        val files =
            File(repos, "prepared-${UUID.randomUUID()}").apply {
                skills.forEach { File(this, "$it/SKILL.md").apply { parentFile.mkdirs() }.writeText("---\nname: $it\n---\n") }
            }
        CollectionFiles.swap(library, collection.id, files.toPath()) {}
    }

    private fun pointTheRepositoriesAt(path: String?) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL", path, REPOS)
        settings.evict()
    }

    private fun collection(
        orgId: UUID,
        name: String,
        url: String,
    ): SkillCollection =
        collections.saveAndFlush(
            SkillCollection(
                id = UUID.randomUUID(),
                orgId = orgId,
                name = name,
                sourceType = SkillSourceType.GITHUB,
                sourceUrl = url,
                status = SkillStatus.READY,
                installedBy = lead,
            ),
        )

    private fun skill(
        collection: SkillCollection,
        name: String,
        status: SkillStatus,
        needsTests: Boolean = false,
    ): Skill =
        skills.saveAndFlush(
            Skill(
                orgId = collection.orgId,
                collectionId = collection.id,
                name = name,
                description = "What $name does.",
                path = name,
                hasScripts = false,
                needsTests = needsTests,
                status = status,
                error = if (status == SkillStatus.FAILED) "SKILL.md has no description" else null,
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

    /** A call of [email]'s in Acme's web. */
    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .header("X-Cruise-Project", web.toString())
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    private companion object {
        const val REPOS = DeliverySettingKeys.REPOS_BASE_PATH
    }
}
