package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.NewOrganizationTemplate
import com.synder.cruise.security.service.OrganizationOnboardingService
import com.synder.cruise.security.service.ProjectService
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate

/**
 * The new-organization wizard's endpoint over HTTP, run by [NewOrganizationIntegrationTest]. A verified
 * person makes an organization and its first project — in no organization, while sign-up is OPEN; a member, in any mode —
 * up to the limit of organizations per person; everyone else is refused with the reason's code, before anything is written.
 *
 * The limiter counts 5 creates an hour from one client, and only a request that passed every other check: each test is a
 * client of its own — its address forwarded as a proxy's would be (`server.request.header.forwarded.strategy: web-server` trusts the
 * loopback's `X-Forwarded-For`) — so no test depends on how many creates the others made.
 */
abstract class NewOrganizationScenarios {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var projectService: ProjectService

    @Autowired lateinit var organizationOnboardingService: OrganizationOnboardingService

    @Autowired lateinit var template: NewOrganizationTemplate

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    @TempDir lateinit var repos: File

    /** Tells this class's people apart from everyone else's in the shared database. */
    protected abstract val tag: String

    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    private val olga get() = "neworg-olga-$tag@acme.example"
    private val uma get() = "neworg-uma-$tag@acme.example"
    private val people get() = listOf(olga, uma)

    private var modeBefore: String? = null
    private var reposBefore: String? = null
    private var templateBefore: String? = null
    private var perPersonBefore: String? = null

    /** This test's client address: one of its own (see the class comment). */
    private val client = "198.51.100.${CLIENTS.incrementAndGet()}"

    @BeforeEach
    fun setUp() {
        person(olga, verified = true)
        person(uma, verified = false)
        modeBefore = platformValue(PlatformSettingKeys.SIGNUP_MODE)
        reposBefore = platformValue(DeliverySettingKeys.REPOS_BASE_PATH)
        templateBefore = platformValue(PlatformSettingKeys.NEW_ORGANIZATION_SETTINGS)
        perPersonBefore = platformValue(PlatformSettingKeys.ORGANIZATIONS_PER_PERSON)
        setPlatform(PlatformSettingKeys.SIGNUP_MODE, "OPEN")
        setPlatform(DeliverySettingKeys.REPOS_BASE_PATH, repos.absolutePath)
    }

    @AfterEach
    fun tearDown() {
        setPlatform(PlatformSettingKeys.SIGNUP_MODE, modeBefore)
        setPlatform(DeliverySettingKeys.REPOS_BASE_PATH, reposBefore)
        setPlatform(PlatformSettingKeys.NEW_ORGANIZATION_SETTINGS, templateBefore)
        setPlatform(PlatformSettingKeys.ORGANIZATIONS_PER_PERSON, perPersonBefore)
        val ids = people.mapNotNull { users.findByEmail(it)?.id }
        for (org in ids.flatMap { jdbc.queryForList("SELECT id FROM organizations WHERE created_by = ?", UUID::class.java, it) }) {
            jdbc.update("DELETE FROM audit_logs WHERE org_id = ?", org)
            jdbc.update("DELETE FROM organizations WHERE id = ?", org)
        }
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?)", olga, uma)
        people.forEach { users.findByEmail(it)?.let(users::delete) }
    }

    @Test
    fun `a verified person in no organization makes an active organization they manage, with its first project`() {
        val response = create(olga, """{"name":" Acme Ltd ","website":"https://acme.example","project":{"name":"Storefront","key":"storefront"}}""")

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(201)
        val body = response.json()
        val orgId = UUID.fromString(body.path("organization").path("id").asText())
        assertThat(body.path("organization").path("name").asText()).isEqualTo("Acme Ltd")
        assertThat(body.path("organization").path("website").asText()).isEqualTo("https://acme.example")
        assertThat(body.path("project").path("key").asText()).isEqualTo("storefront")
        assertThat(body.path("project").path("name").asText()).isEqualTo("Storefront")
        assertThat(body.path("projectProblem").isNull).isTrue()

        val row =
            jdbc.queryForMap(
                "SELECT slug, status, local_sessions, qa_enabled, session_limit, created_by, status_changed_at FROM organizations WHERE id = ?",
                orgId,
            )
        val olgaId = users.findByEmail(olga)!!.id
        assertThat(row["slug"] as String).startsWith("acme-ltd")
        assertThat(body.path("organization").path("slug").asText()).describedAs("where the wizard goes next").isEqualTo(row["slug"])
        assertThat(row["status"]).isEqualTo("ACTIVE")
        assertThat(row["local_sessions"]).isEqualTo(false)
        assertThat(row["qa_enabled"]).isEqualTo(false)
        assertThat(row["session_limit"]).describedAs("one concurrent session, more on request").isEqualTo(1)
        assertThat(row["created_by"]).isEqualTo(olgaId)
        assertThat(row["status_changed_at"]).isNotNull()
        assertThat(
            members.findAllByUserIdOrderByCreatedAtAscIdAsc(olgaId!!).singleOrNull()!!.let { it.orgId to it.isManager },
        ).isEqualTo(orgId to true)

        val orgRows = jdbc.queryForList("SELECT key, value FROM settings WHERE org_id = ? AND project_id IS NULL", orgId)
        assertThat(orgRows.associate { it["key"] to it["value"] }).isEqualTo(template.rows())

        val audit = jdbc.queryForList("SELECT action, details, project_id FROM audit_logs WHERE org_id = ? ORDER BY timestamp", orgId)
        assertThat(audit.map { it["action"] }).containsExactly("create-organization", "create-project")
        assertThat(audit[0]["details"] as String).contains("Created organization Acme Ltd")
        assertThat(audit[1]["details"] as String).contains("Created project Storefront (storefront)")

        val project = projects.findById(UUID.fromString(body.path("project").path("id").asText())).get()
        assertThat(project.orgId).isEqualTo(orgId)
        assertThat(projectService.directoryProblem(project)).isNull()
        assertThat(File(repos, ".projects/${project.storageKey}")).isDirectory()

        val me = call(olga, "GET", "/api/auth/me").json()
        assertThat(me.path("organization").path("id").asText()).isEqualTo(orgId.toString())
        assertThat(me.path("projects").map { it.path("key").asText() }).containsExactly("storefront")
        assertThat(me.path("onboarding").isNull).isTrue()
    }

    /**
     * A new organization starts with four project settings as its own rows — the AI engines' model of each
     * phase and how each signs in, the turns per phase, and the files a pull request's growth leaves out — its Defaults for
     * projects, which its first project's page shows From organization, and which the project reads until it sets a value of
     * its own.
     */
    @Test
    fun `a new organization's projects follow the four project settings it starts with`() {
        val response = create(olga, organization("Defaults", "defaults"))
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(201)
        val orgId =
            UUID.fromString(
                response
                    .json()
                    .path("organization")
                    .path("id")
                    .asText(),
            )
        val uncounted = DeliverySettingKeys.PR_GROWTH_UNCOUNTED_PATHS
        val keys =
            listOf(DeliverySettingKeys.MODELS_BY_PHASE, DeliverySettingKeys.ENGINE_AUTH, DeliverySettingKeys.MAX_TURNS_PER_PHASE, uncounted)

        val orgRows =
            jdbc
                .queryForList("SELECT key, value FROM settings WHERE org_id = ? AND project_id IS NULL", orgId)
                .associate { it["key"] as String to it["value"] as String }
        assertThat(json.readTree(orgRows.getValue(uncounted)).map { it.asText() }).contains("*.lock", "go.sum", "migrations/")
        assertThat(orgRows.filterKeys { it in keys && it != uncounted }).isEqualTo(
            mapOf(
                DeliverySettingKeys.MODELS_BY_PHASE to
                    """{"Default":{"provider":"anthropic","model":"sonnet"},"RESEARCH":{"provider":"anthropic","model":"sonnet"},""" +
                    """"DESIGN":{"provider":"anthropic","model":"sonnet"},"PLAN":{"provider":"anthropic","model":"opus"},""" +
                    """"IMPLEMENT":{"provider":"anthropic","model":"opus"},"REVIEW":{"provider":"anthropic","model":"sonnet"},""" +
                    """"BugFix":{"provider":"anthropic","model":"sonnet"}}""",
                DeliverySettingKeys.ENGINE_AUTH to
                    """{"anthropic":{"method":"apikey"},"openai":{"method":"apikey"},"google":{"method":"apikey"}}""",
                DeliverySettingKeys.MAX_TURNS_PER_PHASE to "200",
            ),
        )
        assertThat(
            jdbc.queryForList("SELECT key FROM settings WHERE org_id = ? AND project_id IS NOT NULL", String::class.java, orgId),
        ).describedAs("the project's own rows").doesNotContainAnyElementsOf(keys)

        val page = call(olga, "GET", "/api/settings/view?page=PROJECT", project = "defaults")
        assertThat(page.statusCode()).describedAs(page.body()).isEqualTo(200)
        val entries = page.json().path("entries").associateBy { it.path("key").asText() }
        for (key in keys) {
            val entry = entries.getValue(key)
            assertThat(entry.path("homeLevel").asText()).describedAs(key).isEqualTo("PROJECT")
            assertThat(entry.path("source").asText()).describedAs(key).isEqualTo("ORG")
            assertThat(entry.path("value").asText()).describedAs(key).isEqualTo(orgRows.getValue(key))
        }
        assertThat(page.json().path("unknown").map { it.path("key").asText() }).doesNotContainAnyElementsOf(keys)

        // On Organization settings they are its Defaults for projects, not "Other settings".
        val organizationPage = call(olga, "GET", "/api/settings/view?page=ORG", project = "defaults").json()
        val defaults = organizationPage.path("projectDefaults").filter { it.path("source").asText() == "ORG" }.associateBy { it.path("key").asText() }
        assertThat(defaults.keys).containsExactlyInAnyOrderElementsOf(keys)
        keys.forEach { assertThat(defaults.getValue(it).path("value").asText()).describedAs(it).isEqualTo(orgRows.getValue(it)) }
        assertThat(organizationPage.path("unknown").map { it.path("key").asText() }).doesNotContainAnyElementsOf(keys)
    }

    /** A member makes another organization, and keeps the first as it was. */
    @Test
    fun `a member makes a second organization they manage, and the first membership stays as it was`() {
        val first = create(olga, organization("First", "first"))
        assertThat(first.statusCode()).describedAs(first.body()).isEqualTo(201)
        val firstId =
            UUID.fromString(
                first
                    .json()
                    .path("organization")
                    .path("id")
                    .asText(),
            )
        val firstMembership = members.findAllByUserIdOrderByCreatedAtAscIdAsc(users.findByEmail(olga)!!.id!!).single()

        val second = create(olga, organization("Second", "second"), project = "first")

        assertThat(second.statusCode()).describedAs(second.body()).isEqualTo(201)
        val secondId =
            UUID.fromString(
                second
                    .json()
                    .path("organization")
                    .path("id")
                    .asText(),
            )
        val held = members.findAllByUserIdOrderByCreatedAtAscIdAsc(users.findByEmail(olga)!!.id!!)
        assertThat(held.map { it.orgId to it.isManager }).containsExactly(firstId to true, secondId to true)
        assertThat(held.first().let { Triple(it.id, it.role?.name, it.createdAt) })
            .isEqualTo(Triple(firstMembership.id, firstMembership.role?.name, firstMembership.createdAt))
        val me = call(olga, "GET", "/api/auth/me").json()
        assertThat(me.path("organizations").map { it.path("id").asText() }).containsExactly(firstId.toString(), secondId.toString())
        assertThat(me.path("canCreateOrganization").asBoolean()).describedAs("2 of 3").isTrue()
        assertThat(madeBy(olga)).isEqualTo(2)
    }

    /** The organizations one person created count while they are not archived; at the limit another is refused. */
    @Test
    fun `past the limit another organization is refused with its number, and an archived one frees a place`() {
        setPlatform(PlatformSettingKeys.ORGANIZATIONS_PER_PERSON, "2")
        assertThat(create(olga, organization("First", "first")).statusCode()).isEqualTo(201)
        assertThat(create(olga, organization("Second", "second")).statusCode()).isEqualTo(201)

        val third = create(olga, organization("Third", "third"))

        assertThat(third.statusCode()).isEqualTo(409)
        assertThat(third.json().path("code").asText()).isEqualTo("ORGANIZATION_LIMIT")
        assertThat(third.json().path("message").asText()).isEqualTo("You can create up to 2 organizations")
        assertThat(madeBy(olga)).isEqualTo(2)
        assertThat(call(olga, "GET", "/api/auth/me").json().path("canCreateOrganization").asBoolean()).isFalse()

        jdbc.update("UPDATE organizations SET status = 'ARCHIVED' WHERE created_by = ? AND name = 'First'", users.findByEmail(olga)!!.id)
        assertThat(call(olga, "GET", "/api/auth/me").json().path("canCreateOrganization").asBoolean()).isTrue()
        val again = create(olga, organization("Third", "third"))
        assertThat(again.statusCode()).describedAs(again.body()).isEqualTo(201)
    }

    /** A member makes an organization whatever the sign-up mode; a person in no organization still needs OPEN. */
    @Test
    fun `while sign-up is closed or by invitation only, a member still makes an organization`() {
        assertThat(create(olga, organization("First", "first")).statusCode()).isEqualTo(201)
        for ((mode, name) in listOf("CLOSED" to "Closed", "INVITE_ONLY" to "Invited")) {
            setPlatform(PlatformSettingKeys.SIGNUP_MODE, mode)

            assertThat(call(olga, "GET", "/api/auth/me").json().path("canCreateOrganization").asBoolean()).describedAs(mode).isTrue()
            val made = create(olga, organization(name, name.lowercase()))

            assertThat(made.statusCode()).describedAs("$mode: ${made.body()}").isEqualTo(201)
        }
        assertThat(madeBy(olga)).isEqualTo(3)
    }

    /**
     * A person whose every organization is suspended or archived is a person in none for making another:
     * only while sign-up is OPEN — with a confirmed address and below the limit, as before. Their organizations are written by the
     * test: the endpoint's creates count against the platform's hourly brake.
     */
    @Test
    fun `a person whose every organization is suspended or archived makes one only while sign-up is open`() {
        memberOf(olga, "Suspended", OrganizationStatus.SUSPENDED)
        memberOf(olga, "Archived", OrganizationStatus.ARCHIVED)
        for (mode in listOf("CLOSED", "INVITE_ONLY")) {
            setPlatform(PlatformSettingKeys.SIGNUP_MODE, mode)

            val refused = create(olga, organization("Too early", "too-early"))

            assertThat(call(olga, "GET", "/api/auth/me").json().path("canCreateOrganization").asBoolean()).describedAs(mode).isFalse()
            assertThat(refused.statusCode()).describedAs("$mode: ${refused.body()}").isEqualTo(409)
            assertThat(refused.json().path("code").asText()).describedAs(mode).isEqualTo("SIGNUP_NOT_OPEN")
        }
        assertThat(madeBy(olga)).isEqualTo(2)

        setPlatform(PlatformSettingKeys.SIGNUP_MODE, "OPEN")
        assertThat(call(olga, "GET", "/api/auth/me").json().path("canCreateOrganization").asBoolean()).isTrue()
        val made = create(olga, organization("Open again", "open-again"))
        assertThat(made.statusCode()).describedAs(made.body()).isEqualTo(201)
    }

    /** One ACTIVE organization among suspended ones makes the person a member: they make another whatever the sign-up mode. */
    @Test
    fun `a person with one active organization among suspended ones makes another while sign-up is closed`() {
        memberOf(olga, "Suspended", OrganizationStatus.SUSPENDED)
        memberOf(olga, "Active", OrganizationStatus.ACTIVE)
        setPlatform(PlatformSettingKeys.SIGNUP_MODE, "CLOSED")

        assertThat(call(olga, "GET", "/api/auth/me").json().path("canCreateOrganization").asBoolean()).isTrue()
        val made = create(olga, organization("Third", "third"))

        assertThat(made.statusCode()).describedAs(made.body()).isEqualTo(201)
        assertThat(madeBy(olga)).isEqualTo(3)
    }

    /**
     * Two creates of one person at the same moment with one place left, on two threads of the test's own: they take turns
     * on the account's row, so one organization is made, and none is left without its manager.
     */
    @Test
    fun `two creates of one person at the same moment with one place left make one organization, and leave none behind`() {
        setPlatform(PlatformSettingKeys.ORGANIZATIONS_PER_PERSON, "1")
        val pool = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        try {
            val calls =
                listOf("Parallel one", "Parallel two").mapIndexed { i, name ->
                    pool.submit(
                        Callable {
                            start.await()
                            create(olga, organization(name, "parallel-$i"))
                        },
                    )
                }
            start.countDown()
            val answers = calls.map { it.get(60, TimeUnit.SECONDS) }

            assertThat(answers.map { it.statusCode() }).containsExactlyInAnyOrder(201, 409)
            assertThat(
                answers
                    .single { it.statusCode() == 409 }
                    .json()
                    .path("code")
                    .asText(),
            ).isEqualTo("ORGANIZATION_LIMIT")
        } finally {
            pool.shutdownNow()
        }
        val olgaId = users.findByEmail(olga)!!.id
        assertThat(madeBy(olga)).isEqualTo(1)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM org_members WHERE user_id = ?", Int::class.java, olgaId)).isEqualTo(1)
        assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM organizations o WHERE o.created_by = ? AND NOT EXISTS (SELECT 1 FROM org_members m WHERE m.org_id = o.id)",
                Int::class.java,
                olgaId,
            ),
        ).isZero()
    }

    /** `/me.canCreateOrganization` for each mode, the limit and a confirmed address, and what a person in none waits for. */
    @Test
    fun `whether a person may create an organization follows the address, the sign-up mode for a person in none, and the limit`() {
        fun me(email: String) = call(email, "GET", "/api/auth/me").json()

        assertThat(me(uma).path("canCreateOrganization").asBoolean()).describedAs("not confirmed").isFalse()
        assertThat(me(olga).path("canCreateOrganization").asBoolean()).describedAs("OPEN, in none").isTrue()
        assertThat(me(olga).path("onboarding").asText()).isEqualTo("CREATE_ORGANIZATION")
        for (mode in listOf("CLOSED", "INVITE_ONLY")) {
            setPlatform(PlatformSettingKeys.SIGNUP_MODE, mode)
            assertThat(me(olga).path("canCreateOrganization").asBoolean()).describedAs("$mode, in none").isFalse()
        }

        setPlatform(PlatformSettingKeys.SIGNUP_MODE, "OPEN")
        setPlatform(PlatformSettingKeys.ORGANIZATIONS_PER_PERSON, "1")
        assertThat(create(olga, organization("Only", "only")).statusCode()).isEqualTo(201)
        assertThat(me(olga).path("canCreateOrganization").asBoolean()).describedAs("at the limit").isFalse()

        // Left the one they made, which goes on with others: in none again, at the limit still.
        jdbc.update("DELETE FROM org_members WHERE user_id = ?", users.findByEmail(olga)!!.id)
        val inNone = me(olga)
        assertThat(inNone.path("canCreateOrganization").asBoolean()).isFalse()
        assertThat(inNone.path("onboarding").asText()).describedAs("OPEN, but at the limit").isEqualTo("WAIT_FOR_INVITATION")
    }

    @Test
    fun `a person whose address is not confirmed is refused, and nothing is made`() {
        val refused = create(uma, organization("Unconfirmed", "unconfirmed"))

        assertThat(refused.statusCode()).isEqualTo(403)
        assertThat(refused.json().path("code").asText()).isEqualTo("EMAIL_NOT_VERIFIED")
        assertThat(refused.json().path("message").asText()).isEqualTo("Confirm your email first")
        assertThat(madeBy(uma)).isZero()
    }

    @Test
    fun `while sign-up is closed or by invitation only, a person in no organization makes none`() {
        for (mode in listOf("CLOSED", "INVITE_ONLY")) {
            setPlatform(PlatformSettingKeys.SIGNUP_MODE, mode)

            val refused = create(olga, organization("Too early", "too-early"))

            assertThat(refused.statusCode()).describedAs(mode).isEqualTo(409)
            assertThat(refused.json().path("code").asText()).describedAs(mode).isEqualTo("SIGNUP_NOT_OPEN")
            assertThat(refused.json().path("message").asText()).isEqualTo("Cruise isn't open for new organizations")
        }
        assertThat(madeBy(olga)).isZero()
    }

    @Test
    fun `a field that breaks its rule is refused with the field named, before anything is written`() {
        val refusals =
            mapOf(
                """{"name":"  ","project":{"name":"Web","key":"web"}}""" to "The organization's name is 1 to 200 characters",
                """{"name":"Acme\nLtd","project":{"name":"Web","key":"web"}}""" to
                    "Enter the organization's name without control characters",
                """{"name":"Acme","website":"acme.example","project":{"name":"Web","key":"web"}}""" to
                    "The website is an http:// or https:// address",
                """{"name":"Acme","website":"https://acme.example/${"p".repeat(240)}","project":{"name":"Web","key":"web"}}""" to
                    "The website is 255 characters at most",
                """{"name":"Acme"}""" to "Name the first project and give it a key",
                """{"name":"Acme","project":{"name":"","key":"web"}}""" to "A project's name is 1 to 200 characters",
                """{"name":"Acme","project":{"name":"Web","key":"Web Site"}}""" to "A project's key is 1 to 40 lower-case letters",
            )

        for ((body, sentence) in refusals) {
            val refused = create(olga, body)

            assertThat(refused.statusCode()).describedAs(body).isEqualTo(400)
            assertThat(refused.json().path("message").asText()).describedAs(body).startsWith(sentence)
        }
        assertThat(madeBy(olga)).isZero()
    }

    @Test
    fun `when the first project cannot be made, the organization is made and the answer says why`() {
        val makeProject = organizationOnboardingService.makeProject
        organizationOnboardingService.makeProject = { _, _, _, _ -> throw IllegalStateException("The project could not be made just now") }
        val response =
            try {
                create(olga, organization("No project", "no-project"))
            } finally {
                organizationOnboardingService.makeProject = makeProject
            }

        assertThat(response.statusCode()).isEqualTo(201)
        assertThat(response.json().path("project").isNull).isTrue()
        assertThat(response.json().path("projectProblem").asText()).isEqualTo("The project could not be made just now")
        val orgId =
            UUID.fromString(
                response
                    .json()
                    .path("organization")
                    .path("id")
                    .asText(),
            )
        assertThat(jdbc.queryForObject("SELECT status FROM organizations WHERE id = ?", String::class.java, orgId)).isEqualTo("ACTIVE")
        assertThat(projects.findByOrgIdOrderByCreatedAtAsc(orgId)).isEmpty()
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(users.findByEmail(olga)!!.id!!).singleOrNull()!!.orgId).isEqualTo(orgId)
    }

    @Test
    fun `a template no save would take refuses the wizard with a sentence that names nothing of it`() {
        setPlatform(PlatformSettingKeys.NEW_ORGANIZATION_SETTINGS, """{"sources.jira":{},"delivery.github-org":"acme-org"}""")

        val refused = create(olga, organization("Templated", "templated"))

        assertThat(refused.statusCode()).isEqualTo(409)
        assertThat(refused.json().path("message").asText()).isEqualTo("Cruise can't create organizations right now — the Cruise team has been told.")
        assertThat(refused.body()).doesNotContain("sources.").doesNotContain("acme-org").doesNotContain("Settings")
        assertThat(madeBy(olga)).isZero()
    }

    @Test
    fun `a first project whose directory could not be made is said so without the directory's name`() {
        val notADirectory = File(repos, "a-file").apply { writeText("not a directory") }
        setPlatform(DeliverySettingKeys.REPOS_BASE_PATH, notADirectory.absolutePath)

        val response = create(olga, organization("No directory", "no-directory"))

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(201)
        val project =
            projects
                .findById(
                    UUID.fromString(
                        response
                            .json()
                            .path("project")
                            .path("id")
                            .asText(),
                    ),
                ).get()
        assertThat(
            response
                .json()
                .path("project")
                .path("directoryProblem")
                .asText(),
        ).isEqualTo("Directory not created")
        assertThat(response.body()).doesNotContain(project.storageKey)
    }

    @Test
    fun `a new organization writes nothing of the seed organization's - no audit row of its own or of nobody's, no settings row`() {
        val settingsBefore = seedSettings()

        val response = create(olga, organization("Apart", "apart"))

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(201)
        val orgId =
            UUID.fromString(
                response
                    .json()
                    .path("organization")
                    .path("id")
                    .asText(),
            )
        assertThat(
            jdbc.queryForList("SELECT org_id FROM audit_logs WHERE username = ?", UUID::class.java, olga),
        ).describedAs("every audit row of the create is the new organization's").isNotEmpty().allMatch { it == orgId }
        assertThat(seedSettings()).isEqualTo(settingsBefore)
    }

    /** The seed organization's settings rows — its own and its projects' — each as it stands now. */
    private fun seedSettings(): List<Map<String, Any?>> =
        jdbc.queryForList("SELECT id, key, project_id, value, encrypted FROM settings WHERE org_id = ? ORDER BY id", SeedTenancy.ORG_ID)

    private fun organization(
        name: String,
        key: String,
    ) = """{"name":"$name","website":"","project":{"name":"$name","key":"$key"}}"""

    private fun create(
        email: String,
        body: String,
        project: String? = null,
    ) = call(email, "POST", "/api/organizations", body, project)

    private fun madeBy(email: String): Int =
        jdbc.queryForObject("SELECT count(*) FROM organizations WHERE created_by = ?", Int::class.java, users.findByEmail(email)!!.id) ?: 0

    /** An organization named [name] in [status], made by [email] — who is its manager — as the test writes it. */
    private fun memberOf(
        email: String,
        name: String,
        status: OrganizationStatus,
    ) {
        val person = users.findByEmail(email)!!
        val slug = "neworg-${name.lowercase()}-$tag"
        val organization = organizations.save(Organization(slug = slug, name = name, status = status, createdBy = person.id))
        members.save(OrgMember(orgId = organization.id!!, userId = person.id!!, role = roles.findByName(Roles.MANAGER)))
    }

    private fun person(
        email: String,
        verified: Boolean,
    ) = users.save(
        User(
            email = email,
            authProvider = AuthProvider.LOCAL,
            roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER))),
            emailVerifiedAt = if (verified) Instant.now() else null,
        ),
    )

    private fun platformValue(key: String): String? =
        jdbc
            .queryForList(
                "SELECT value FROM settings WHERE key = ? AND org_id IS NULL AND project_id IS NULL",
                String::class.java,
                key,
            ).singleOrNull()

    private fun setPlatform(
        key: String,
        value: String?,
    ) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL AND project_id IS NULL", value, key)
        settings.evict()
    }

    /** [method] [path] as [email], in [project] (its key) when one is named. */
    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
        project: String? = null,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .header("X-Forwarded-For", client)
                .apply { project?.let { header("X-Cruise-Project", it) } }
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    private companion object {
        /** Hands out each test's client address — both contexts' tests together, so none is given another's. */
        val CLIENTS = AtomicInteger()
    }
}
