package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.PhaseStatus
import com.synder.cruise.delivery.external.service.AgentRegistryService
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.AgentSession
import com.synder.cruise.delivery.service.AgentSessionManager
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.delivery.service.LocalSessionPolicy
import com.synder.cruise.delivery.service.QaFeature
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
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
 * The platform's administration of organizations over HTTP. Acme (slug `acme-admin-orgs`) has web and
 * api, Globex web. Ada is a platform ADMIN in Acme who manages nothing; Bea manages Acme and is no ADMIN; Gil develops in
 * Globex's web and owns its agent. Globex is the organization suspended here.
 *
 * The context is UsersPageIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class AdminOrganizationsIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var agents: DeliveryAgentRepository

    @Autowired lateinit var settingsRows: SettingsRepository

    @Autowired lateinit var sessions: AgentSessionManager

    @Autowired lateinit var localSessions: LocalSessionPolicy

    @Autowired lateinit var qa: QaFeature

    @Autowired lateinit var deliveryService: DeliveryService

    @Autowired lateinit var tenancy: Tenancy

    @Autowired lateinit var dataSource: DataSource

    private val ada = "admin-orgs-ada@acme.example"
    private val bea = "admin-orgs-bea@acme.example"
    private val gil = "admin-orgs-gil@globex.example"
    private val agentToken = "admin-orgs-agent-token-${UUID.randomUUID()}"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    private val globex get() = fixture.globex.id!!
    private val acme get() = fixture.acme.id!!

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "admin-orgs")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(ada, "Ada", "Admin", Roles.ADMIN), acme)
        join.join(user(bea, "Bea", "Boss"), acme, manager = true)
        join.join(user(gil, "Gil", "Dev", Roles.DEVELOPER), globex, projects = mapOf(fixture.globexWeb.projectId!! to setOf(Roles.DEVELOPER)))
        TenantContext.run(fixture.globexWeb) {
            agents.save(
                DeliveryAgent(name = "admin-orgs-agent", ownerEmail = gil, phases = "IMPLEMENT", tokenHash = AgentRegistryService.sha256(agentToken)),
            )
        }
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?, ?)", ada, bea, gil)
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", acme, globex)
        listOf(ada, bea, gil).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `the administration is a platform admin's alone - 401 without a sign-in, 403 for a manager who is not one`() {
        val endpoints =
            listOf(
                Triple("GET", "/api/admin/organizations", null),
                Triple("POST", "/api/admin/organizations/$globex/suspend", """{"reason":"No"}"""),
                Triple("POST", "/api/admin/organizations/$globex/resume", null),
                Triple("PUT", "/api/admin/organizations/$globex/local-sessions", """{"enabled":true}"""),
                Triple("PUT", "/api/admin/organizations/$globex/session-limit", """{"limit":2}"""),
            )

        for ((method, path, body) in endpoints) {
            assertThat(call(null, method, path, body).statusCode()).describedAs("$method $path signed out").isEqualTo(401)
            assertThat(call(bea, method, path, body).statusCode()).describedAs("$method $path as a manager").isEqualTo(403)
        }
        assertThat(organizations.findById(globex).get().status).isEqualTo(OrganizationStatus.ACTIVE)
        assertThat(organizations.findById(globex).get().localSessions).isFalse()
        assertThat(organizations.findById(globex).get().sessionLimit).describedAs("as made: 1").isEqualTo(1)
    }

    /**
     * Session limits: how many sessions an organization may hold at once, of its own — 1 or more, or none of its
     * own for the server's limit alone — set by a platform admin, read by the next claim of a slot, and in the platform audit.
     */
    @Test
    fun `a platform admin sets an organization's own session limit, clears it, and cannot set it below 1`() {
        val held = TenantContext.run(fixture.globexWeb) { sessions.reserveSlot(UUID.randomUUID()) }
        try {
            assertThat(TenantContext.run(fixture.globexWeb) { sessions.organizationFull() }).describedAs("1, as made").isTrue()
            val raised = call(ada, "PUT", "/api/admin/organizations/$globex/session-limit", """{"limit":2}""")
            assertThat(raised.statusCode()).describedAs(raised.body()).isEqualTo(200)
            assertThat(TenantContext.run(fixture.globexWeb) { sessions.organizationFull() }).describedAs("2: one more may start").isFalse()

            val set = call(ada, "PUT", "/api/admin/organizations/$globex/session-limit", """{"limit":1}""")

            assertThat(set.statusCode()).describedAs(set.body()).isEqualTo(200)
            assertThat(set.json().path("sessionLimit").asInt()).isEqualTo(1)
            assertThat(organizations.findById(globex).get().sessionLimit).isEqualTo(1)
            assertThat(TenantContext.run(fixture.globexWeb) { sessions.organizationFull() }).describedAs("the next claim reads it").isTrue()
            assertThat(
                call(
                    ada,
                    "GET",
                    "/api/admin/organizations",
                ).json().single { it.path("id").asText() == globex.toString() }.path("sessionLimit").asInt(),
            ).isEqualTo(1)
            val page = call(ada, "GET", "/api/admin/organizations/$globex").json()
            assertThat(page.path("sessionLimit").asInt()).isEqualTo(1)
            assertThat(page.path("platformSessionLimit").asInt()).isEqualTo(sessions.sessionLimit())
            assertThat(page.path("sessionsInUse").asInt()).describedAs("the start Globex is preparing").isEqualTo(1)
            val audited =
                jdbc.queryForList(
                    "SELECT details FROM audit_logs WHERE username = ? AND action = 'set-organization-session-limit' AND target_id = ? " +
                        "ORDER BY timestamp",
                    String::class.java,
                    ada,
                    globex.toString(),
                )
            assertThat(audited).hasSize(2)
            assertThat(audited[0]).contains("Concurrent sessions of Globex: 2 of its own")
            assertThat(audited[1]).contains("Concurrent sessions of Globex: 1 of its own")

            val cleared = call(ada, "PUT", "/api/admin/organizations/$globex/session-limit", """{"limit":null}""")

            assertThat(cleared.statusCode()).isEqualTo(200)
            assertThat(cleared.json().path("sessionLimit").isNull).isTrue()
            assertThat(organizations.findById(globex).get().sessionLimit).isNull()
            assertThat(TenantContext.run(fixture.globexWeb) { sessions.organizationFull() }).isFalse()

            // Never a limit removed by accident: a body without "limit", with a key misspelled or another besides, is refused.
            for (body in listOf("""{"limit":0}""", """{"limit":-1}""", "{}", """{"limt":2}""", """{"limit":2,"note":"x"}""", """{"limit":"2"}""")) {
                val refused = call(ada, "PUT", "/api/admin/organizations/$globex/session-limit", body)
                assertThat(refused.statusCode()).describedAs(body).isEqualTo(400)
            }
            assertThat(organizations.findById(globex).get().sessionLimit).isNull()
            assertThat(call(ada, "PUT", "/api/admin/organizations/${UUID.randomUUID()}/session-limit", """{"limit":1}""").statusCode())
                .isEqualTo(404)
        } finally {
            sessions.releaseSlot(held)
        }
        assertThat(sessions.activeSessionCount(globex)).isZero()
    }

    /** Legacy mode is gone, and the line that said whether it was on with it. */
    @Test
    fun `there is no tenancy line any more`() {
        assertThat(call(ada, "GET", "/api/admin/tenancy").statusCode()).isEqualTo(404)
    }

    @Test
    fun `the list is every organization's metadata by name, and nothing of what is inside them`() {
        settingsRows.save(
            SettingsEntry(
                key = "JIRA_URL",
                value = "https://globex-secret.atlassian.net",
                category = SettingsCategory.INTEGRATION_TOKEN,
                orgId = globex,
            ),
        )
        TenantContext.run(fixture.globexWeb) { tasks.save(DeliveryTask(issueKey = "GLX-7", summary = "The globex secret plan")) }

        val response = call(ada, "GET", "/api/admin/organizations")

        assertThat(response.statusCode()).isEqualTo(200)
        assertThat(response.body()).doesNotContain("globex-secret").doesNotContain("GLX-7").doesNotContain("secret plan")
        val rows = response.json().toList()
        val names = rows.map { it.path("name").asText() }
        assertThat(names).isEqualTo(names.sortedWith(String.CASE_INSENSITIVE_ORDER)).contains("Acme", "Seed", "Globex")
        val row = rows.single { it.path("id").asText() == globex.toString() }
        assertThat(row.path("status").asText()).isEqualTo("ACTIVE")
        assertThat(row.path("statusReason").isNull).isTrue()
        assertThat(row.path("localSessions").asBoolean()).isFalse()
        assertThat(row.path("qaEnabled").asBoolean()).isFalse()
        assertThat(row.path("projects").path("live").asInt()).isEqualTo(1)
        assertThat(row.path("projects").path("archived").asInt()).isEqualTo(0)
        assertThat(row.path("firstProject").path("key").asText()).isEqualTo("web")
        assertThat(row.path("members").asInt()).isEqualTo(1)
        assertThat(row.path("managers").size()).isZero()
        val acmeRow = rows.single { it.path("id").asText() == acme.toString() }
        assertThat(acmeRow.path("managers").map { it.path("name").asText() to it.path("email").asText() }).containsExactly("Bea Boss" to bea)
        assertThat(acmeRow.path("projects").path("live").asInt()).isEqualTo(2)
        val seed = rows.single { it.path("id").asText() == SeedTenancy.ORG_ID.toString() }
        assertThat(seed.path("localSessions").asBoolean()).isTrue()
        assertThat(seed.path("qaEnabled").asBoolean()).isTrue()

        assertThat(
            call(ada, "GET", "/api/admin/organizations?status=SUSPENDED").json().map { it.path("id").asText() },
        ).doesNotContain(globex.toString())
        assertThat(call(ada, "GET", "/api/admin/organizations?status=ACTIVE").json().map { it.path("id").asText() }).contains(globex.toString())
        assertThat(call(ada, "GET", "/api/admin/organizations?status=SLEEPING").statusCode()).isEqualTo(400)
    }

    @Test
    fun `a suspended organization's people, agent, jobs and running session stop, and resuming gives them back`() {
        val task = TenantContext.run(fixture.globexWeb) { tasks.save(running("GLX-1")) }
        val process = ProcessBuilder("sleep", "30").start()
        sessions.activeSessions[task.id!!] = AgentSession(task.id!!, process, Thread {}.apply { isDaemon = true }, onDone = null)
        assertThat(call(gil, "GET", "/api/delivery/page").statusCode()).isEqualTo(200)
        assertThat(agentCall().statusCode()).isEqualTo(200)

        val suspended = call(ada, "POST", "/api/admin/organizations/$globex/suspend", """{"reason":"  Unpaid invoice "}""")

        assertThat(suspended.statusCode()).describedAs(suspended.body()).isEqualTo(200)
        assertThat(suspended.json().path("status").asText()).isEqualTo("SUSPENDED")
        assertThat(suspended.json().path("statusReason").asText()).isEqualTo("Unpaid invoice")
        assertThat(suspended.json().path("statusChangedAt").isNull).isFalse()
        assertThat(sessions.isSessionActive(task.id!!)).isFalse()
        assertThat(process.waitFor(5, TimeUnit.SECONDS)).isTrue()
        assertThat(TenantContext.run(fixture.globexWeb) { tasks.findById(task.id!!).get().phaseStatus }).isEqualTo(PhaseStatus.FAILED)
        val refused = call(gil, "GET", "/api/delivery/page")
        assertThat(refused.statusCode()).isEqualTo(403)
        assertThat(refused.json().path("code").asText()).isEqualTo("ORG_NOT_ACTIVE")
        val me = call(gil, "GET", "/api/auth/me")
        assertThat(me.statusCode()).isEqualTo(200)
        assertThat(
            me
                .json()
                .path("organization")
                .path("status")
                .asText(),
        ).isEqualTo("SUSPENDED")
        assertThat(agentCall().statusCode()).isEqualTo(401)
        assertThat(visitedProjects()).doesNotContain(fixture.globexWeb.projectId)
        val audit =
            jdbc.queryForMap(
                "SELECT module, org_id, details, target_entity, target_id FROM audit_logs WHERE username = ? AND action = 'suspend-organization'",
                ada,
            )
        assertThat(audit["module"]).isEqualTo("platform")
        assertThat(audit["org_id"]).isNull()
        assertThat(audit["target_entity"] to audit["target_id"]).isEqualTo("organization" to globex.toString())
        assertThat(audit["details"] as String).contains("Suspended Globex: Unpaid invoice")

        val resumed = call(ada, "POST", "/api/admin/organizations/$globex/resume")

        assertThat(resumed.statusCode()).isEqualTo(200)
        assertThat(resumed.json().path("status").asText()).isEqualTo("ACTIVE")
        assertThat(resumed.json().path("statusReason").isNull).isTrue()
        assertThat(call(gil, "GET", "/api/delivery/page").statusCode()).isEqualTo(200)
        assertThat(agentCall().statusCode()).isEqualTo(200)
        assertThat(visitedProjects()).contains(fixture.globexWeb.projectId)
        assertThat(
            jdbc.queryForObject("SELECT details FROM audit_logs WHERE username = ? AND action = 'resume-organization'", String::class.java, ada),
        ).contains("Resumed Globex")
    }

    @Test
    fun `an admin whose own organization is suspended still lists the organizations and resumes it`() {
        organizations.save(organizations.findById(acme).get().apply { status = OrganizationStatus.SUSPENDED })

        assertThat(call(ada, "GET", "/api/admin/organizations").statusCode()).isEqualTo(200)
        val resumed = call(ada, "POST", "/api/admin/organizations/$acme/resume")

        assertThat(resumed.statusCode()).isEqualTo(200)
        assertThat(organizations.findById(acme).get().status).isEqualTo(OrganizationStatus.ACTIVE)
    }

    @Test
    fun `local sessions turned on let the organization's next local start through the gate, and off keep it out`() {
        fun refusal() = TenantContext.run(fixture.globexWeb) { localSessions.refusal(claude = false) }
        assertThat(refusal()).startsWith("Sessions of Globex do not run on this server")

        val on = call(ada, "PUT", "/api/admin/organizations/$globex/local-sessions", """{"enabled":true}""")

        assertThat(on.statusCode()).isEqualTo(200)
        assertThat(on.json().path("localSessions").asBoolean()).isTrue()
        assertThat(refusal()).isNull()
        assertThat(call(ada, "PUT", "/api/admin/organizations/$globex/local-sessions", """{"enabled":false}""").statusCode()).isEqualTo(200)
        assertThat(refusal()).isNotNull()
    }

    /** QA is a switch of the organization's page — no SQL — and without it nothing names a QA phase. */
    @Test
    fun `QA turned on gives the organization its QA phases, and stays on while one of its tasks is being tested`() {
        fun hasQa() = TenantContext.run(fixture.globexWeb) { qa.enabled() }

        fun stages() = TenantContext.run(fixture.globexWeb) { deliveryService.phaseGroups().map { it.group } }

        assertThat(hasQa()).isFalse()
        assertThat(stages()).containsExactly("ANALYSIS", "DEVELOPMENT")

        val on = call(ada, "PUT", "/api/admin/organizations/$globex/qa", """{"enabled":true}""")

        assertThat(on.statusCode()).isEqualTo(200)
        assertThat(on.json().path("qaEnabled").asBoolean()).isTrue()
        assertThat(hasQa()).isTrue()
        assertThat(stages()).containsExactly("ANALYSIS", "DEVELOPMENT", "QA")

        val tested =
            TenantContext.run(fixture.globexWeb) {
                tasks.save(DeliveryTask(issueKey = "GLX-21", summary = "Being tested", phase = DeliveryPhase.TESTING))
            }
        val refused = call(ada, "PUT", "/api/admin/organizations/$globex/qa", """{"enabled":false}""")
        assertThat(refused.statusCode()).isEqualTo(409)
        assertThat(refused.json().path("message").asText())
            .isEqualTo("QA stays on: GLX-21 is in a QA phase. Finish its testing or take it back to Review first")
        assertThat(hasQa()).isTrue()

        TenantContext.run(fixture.globexWeb) { tasks.save(tested.apply { phase = DeliveryPhase.DONE }) }
        assertThat(call(ada, "PUT", "/api/admin/organizations/$globex/qa", """{"enabled":false}""").statusCode()).isEqualTo(200)
        assertThat(hasQa()).isFalse()
        assertThat(stages()).containsExactly("ANALYSIS", "DEVELOPMENT")
        assertThat(call(ada, "PUT", "/api/admin/organizations/$globex/qa", "{}").statusCode()).isEqualTo(400)
    }

    /** QA is the organization's manager's to turn on too — and a project of an organization that has it may go without. */
    @Test
    fun `a manager turns the organization's QA on, and a project follows it unless QA is switched off for the project`() {
        fun hasQa(project: Tenant) = TenantContext.run(project) { qa.enabled() }
        assertThat(hasQa(fixture.acmeWeb)).describedAs("off until somebody turns it on").isFalse()
        assertThat(call(gil, "PUT", "/api/org/qa", """{"enabled":true}""").statusCode()).describedAs("not a manager").isEqualTo(403)

        val on = call(bea, "PUT", "/api/org/qa", """{"enabled":true}""")

        assertThat(on.statusCode()).describedAs(on.body()).isEqualTo(200)
        assertThat(
            on
                .json()
                .path("capabilities")
                .path("qa")
                .asBoolean(),
        ).isTrue()
        assertThat(hasQa(fixture.acmeWeb)).isTrue()
        assertThat(hasQa(fixture.acmeApi)).isTrue()
        assertThat(hasQa(fixture.globexWeb)).describedAs("another organization's project").isFalse()

        val off = call(bea, "PATCH", "/api/org/projects/${fixture.acmeApi.projectId}", """{"qa":false}""")

        assertThat(off.statusCode()).describedAs(off.body()).isEqualTo(200)
        assertThat(off.json().path("qaEnabled").asBoolean()).isFalse()
        assertThat(hasQa(fixture.acmeApi)).isFalse()
        assertThat(hasQa(fixture.acmeWeb)).describedAs("the organization's other project").isTrue()
        assertThat(TenantContext.run(fixture.acmeApi) { deliveryService.phaseGroups().map { it.group } }).containsExactly("ANALYSIS", "DEVELOPMENT")
        assertThat(
            TenantContext.run(fixture.acmeWeb) { deliveryService.phaseGroups().map { it.group } },
        ).containsExactly("ANALYSIS", "DEVELOPMENT", "QA")
        assertThatThrownBy { TenantContext.run(fixture.acmeApi) { qa.require() } }.hasMessage("QA is switched off for this project")
        // The QA role is given only in a project that has QA.
        val invited =
            call(
                bea,
                "POST",
                "/api/org/invitations",
                """{"email":"admin-orgs-new@acme.example","orgRole":"MEMBER","projects":[{"projectId":"${fixture.acmeApi.projectId}","roles":["QA"]}]}""",
            )
        assertThat(invited.statusCode()).describedAs(invited.body()).isEqualTo(400)
        assertThat(invited.json().path("message").asText()).isEqualTo("QA is switched off for API: the QA role can't be given in it")

        // A project keeps QA while one of its tasks is being tested, as an organization does.
        TenantContext.run(
            fixture.acmeWeb,
        ) { tasks.save(DeliveryTask(issueKey = "ACM-31", summary = "Being tested", phase = DeliveryPhase.PREPARATION)) }
        val refused = call(bea, "PATCH", "/api/org/projects/${fixture.acmeWeb.projectId}", """{"qa":false}""")
        assertThat(refused.statusCode()).isEqualTo(409)
        assertThat(refused.json().path("message").asText())
            .isEqualTo("QA stays on: ACM-31 is in a QA phase. Finish its testing or take it back to Review first")
        assertThat(hasQa(fixture.acmeWeb)).isTrue()

        // Back to the organization's: the project has QA again.
        assertThat(
            call(bea, "PATCH", "/api/org/projects/${fixture.acmeApi.projectId}", """{"qa":true}""").json().path("qaEnabled").asBoolean(),
        ).isTrue()
        assertThat(hasQa(fixture.acmeApi)).isTrue()
    }

    @Test
    fun `a change the organization's state does not allow is refused with the reason`() {
        val unknown = UUID.randomUUID()
        assertThat(call(ada, "POST", "/api/admin/organizations/$unknown/suspend", """{"reason":"Gone"}""").statusCode()).isEqualTo(404)
        assertThat(call(ada, "POST", "/api/admin/organizations/$globex/suspend", """{"reason":"  "}""").statusCode()).isEqualTo(400)
        assertThat(call(ada, "POST", "/api/admin/organizations/$globex/suspend", """{"reason":"${"x".repeat(501)}"}""").statusCode()).isEqualTo(400)
        assertThat(call(ada, "PUT", "/api/admin/organizations/$globex/local-sessions", "{}").statusCode()).isEqualTo(400)
        val notSuspended = call(ada, "POST", "/api/admin/organizations/$globex/resume")
        assertThat(notSuspended.statusCode()).isEqualTo(409)
        assertThat(notSuspended.json().path("message").asText()).isEqualTo("Globex is not suspended")
        assertThat(
            jdbc.queryForList(
                "SELECT target_id FROM audit_logs WHERE username = ? AND action = 'resume-organization' AND outcome = 'FAILURE'",
                String::class.java,
                ada,
            ),
        ).describedAs("a refusal names its organization too").containsExactly(globex.toString())

        assertThat(call(ada, "POST", "/api/admin/organizations/$globex/suspend", """{"reason":"Once"}""").statusCode()).isEqualTo(200)
        val suspendedAt = organizations.findById(globex).get().statusChangedAt
        val twice = call(ada, "POST", "/api/admin/organizations/$globex/suspend", """{"reason":"Twice"}""")

        assertThat(twice.statusCode()).describedAs("a second suspend only stops what it runs again").isEqualTo(200)
        assertThat(twice.json().path("statusReason").asText()).isEqualTo("Once")
        assertThat(organizations.findById(globex).get().let { it.statusReason to it.statusChangedAt }).isEqualTo("Once" to suspendedAt)

        for (status in listOf(OrganizationStatus.PENDING, OrganizationStatus.ARCHIVED)) {
            organizations.save(organizations.findById(globex).get().apply { this.status = status })

            val refused = call(ada, "POST", "/api/admin/organizations/$globex/suspend", """{"reason":"Not active"}""")

            assertThat(refused.statusCode()).describedAs("$status").isEqualTo(409)
            assertThat(
                refused.json().path("message").asText(),
            ).isEqualTo("Globex is ${status.name.lowercase()}: only an active organization can be suspended")
            assertThat(call(ada, "POST", "/api/admin/organizations/$globex/resume").statusCode()).describedAs("$status").isEqualTo(409)
            assertThat(organizations.findById(globex).get().status).isEqualTo(status)
        }
    }

    @Test
    fun `suspending Globex stops its session and leaves another organization's running one alone`() {
        val stopped = TenantContext.run(fixture.globexWeb) { tasks.save(running("GLX-2")) }
        val kept = TenantContext.run(fixture.acmeWeb) { tasks.save(running("ACM-2")) }
        val processes = listOf(stopped, kept).associate { it.id!! to ProcessBuilder("sleep", "30").start() }
        processes.forEach { (taskId, process) ->
            sessions.activeSessions[taskId] = AgentSession(taskId, process, Thread {}.apply { isDaemon = true }, onDone = null)
        }
        try {
            val suspended = call(ada, "POST", "/api/admin/organizations/$globex/suspend", """{"reason":"Unpaid invoice"}""")

            assertThat(suspended.statusCode()).describedAs(suspended.body()).isEqualTo(200)
            assertThat(sessions.isSessionActive(stopped.id!!)).isFalse()
            assertThat(TenantContext.run(fixture.globexWeb) { tasks.findById(stopped.id!!).get().phaseStatus }).isEqualTo(PhaseStatus.FAILED)
            assertThat(sessions.isSessionActive(kept.id!!)).describedAs("Acme's session").isTrue()
            assertThat(processes.getValue(kept.id!!).isAlive).isTrue()
            assertThat(TenantContext.run(fixture.acmeWeb) { tasks.findById(kept.id!!).get().phaseStatus }).isEqualTo(PhaseStatus.RUNNING)
        } finally {
            processes.forEach { (taskId, process) ->
                sessions.activeSessions.remove(taskId)
                process.destroyForcibly()
            }
        }
    }

    private fun running(issueKey: String) =
        DeliveryTask(issueKey = issueKey).apply {
            phase = DeliveryPhase.IMPLEMENT
            phaseStatus = PhaseStatus.RUNNING
        }

    /** The projects a background pass visits now. */
    private fun visitedProjects(): List<UUID?> {
        val visited = mutableListOf<UUID?>()
        tenancy.forEachActiveProject("admin-orgs test") { visited += it.projectId }
        return visited
    }

    private fun agentCall(): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("$base/api/agent/implement/available"))
                .header("Authorization", "Bearer $agentToken")
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun user(
        email: String,
        firstName: String,
        lastName: String,
        vararg onAccount: String,
    ): User {
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        return users.save(User(email = email, firstName = firstName, lastName = lastName, authProvider = AuthProvider.GOOGLE, roles = held))
    }

    private fun call(
        email: String?,
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        email?.let { request.header("Authorization", "Bearer ${tokens.accessTokenOf(it, users)}") }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())
}
