package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.configuration.CorsOrigins
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.MemberService
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import com.synder.cruise.tenancy.service.AccessDecision
import com.synder.cruise.tenancy.service.TenantAccessService
import com.synder.cruise.tenancy.service.TenantRefusal
import jakarta.persistence.EntityManagerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.hibernate.SessionFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.data.domain.PageRequest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles

/**
 * The Members API end to end: a real server, real requests with access tokens, the people and
 * projects in the database. Acme has two projects, web and api, and Globex one. Bea manages Acme; Dana is a member given
 * web as a DEVELOPER; Ada is a platform admin in Acme who manages nothing; Otto is Globex's.
 *
 * The application context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class OrgMembersIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var tenantAccessService: TenantAccessService

    @Autowired lateinit var audit: AuditLogRepository

    @Autowired lateinit var memberService: MemberService

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var entityManagerFactory: EntityManagerFactory

    @Autowired lateinit var cors: CorsOrigins

    private val boss = "members-boss@acme.example"
    private val deputy = "members-deputy@acme.example"
    private val dev = "members-dev@acme.example"
    private val admin = "members-admin@acme.example"
    private val outsider = "members-outsider@globex.example"
    private val newcomer = "members-newcomer@acme.example"
    private val stranger = "members-stranger@nowhere.example"
    private val seedMember = "members-cleo@seed.example"
    private val extras = (1..3).map { "members-extra-$it@acme.example" }

    private lateinit var fixture: TenancyFixture
    private lateinit var join: TenancyMembers
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val pool = Executors.newFixedThreadPool(2)

    private val web get() = fixture.acmeWeb.projectId!!
    private val api get() = fixture.acmeApi.projectId!!
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "members")
        join = TenancyMembers(members, projectMembers, roles)
        join.join(user(boss, "Bea", "Boss"), fixture.acme.id!!, manager = true)
        join.join(user(dev, "Dana", "Lee"), fixture.acme.id!!, projects = mapOf(web to setOf(Roles.DEVELOPER)))
        join.join(user(admin, "Ada", "Admin", Roles.ADMIN), fixture.acme.id!!)
        join.join(user(outsider, "Otto", "Out"), fixture.globex.id!!, projects = mapOf(fixture.globexWeb.projectId!! to setOf(Roles.QA)))
    }

    @AfterEach
    fun tearDown() {
        pool.shutdownNow()
        SecurityContextHolder.clearContext()
        // The audit rows these requests wrote name Acme: deleting Acme would leave them with no organization, which
        // TenancyMigrationIntegrationTest's check of audit rows refuses. AuditTenancyIntegrationTest deletes its own the same way.
        JdbcTemplate(dataSource).update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", fixture.acme.id, fixture.globex.id)
        JdbcTemplate(dataSource).update("DELETE FROM audit_logs WHERE username = ?", seedMember)
        (listOf(boss, deputy, dev, admin, outsider, newcomer, stranger, seedMember) + extras).forEach {
            users.findByEmail(it)?.let(users::delete)
        }
        fixture.close()
    }

    @Test
    fun `a manager lists the organization's people only, with their access per project`() {
        val response = call(boss, "GET", "/api/org/members")

        assertThat(response.statusCode()).isEqualTo(200)
        val body = response.json()
        assertThat(body.path("projects").map { it.path("key").asText() }).containsExactly("web", "api")
        val people = body.path("members").associateBy { it.path("email").asText() }
        assertThat(people.keys).containsExactlyInAnyOrder(boss, dev, admin)
        assertThat(people.getValue(boss).path("orgRole").asText()).isEqualTo("MANAGER")
        assertThat(people.getValue(dev).path("projects").map { it.path("projectId").asText() to it.path("roles").map { r -> r.asText() } })
            .containsExactly(web.toString() to listOf(Roles.DEVELOPER))
        assertThat(people.getValue(boss).path("canDisable").asBoolean()).describedAs("not their own account").isFalse()
        assertThat(people.getValue(admin).path("canDisable").asBoolean()).describedAs("a platform admin's account").isFalse()
        assertThat(people.getValue(dev).path("canDisable").asBoolean()).isTrue()
        assertThat(people.values.map { it.has("canDelete") }).describedAs("account deletion is the admin panel's").containsOnly(false)
        assertThat(people.getValue(dev).path("canRemove").asBoolean()).isTrue()
        assertThat(
            tenantAccessService
                .membershipsOf(boss)
                .single()
                .projects
                .map { it.project.key },
        ).describedAs("a manager reaches every project")
            .containsExactly("web", "api")
    }

    @Test
    fun `one change gives a project with QA and takes another away, and access follows at once`() {
        val change = """{"projects":[{"projectId":"$api","access":true,"roles":["QA"]},{"projectId":"$web","access":false}]}"""

        val response = call(boss, "PATCH", "/api/org/members/${idOf(dev)}", change)

        assertThat(response.statusCode()).isEqualTo(200)
        assertThat(response.json().path("projects").map { it.path("projectId").asText() }).containsExactly(api.toString())
        assertThat((tenantAccessService.decide(dev, "web") as AccessDecision.Refused).refusal.code).isEqualTo(TenantRefusal.NO_PROJECT_ACCESS)
        assertThat((tenantAccessService.decide(dev, "api") as AccessDecision.Granted).grant.roles).containsExactly(Roles.QA)
        assertThat(auditDetails("update-member")).contains("Dana Lee: API: access as QA; Web: access removed")
    }

    @Test
    fun `the organization's only manager stays one, and the refused change writes nothing of itself`() {
        val bossId = idOf(boss)
        val change = """{"firstName":"Renamed","orgRole":"MEMBER","projects":[{"projectId":"$web","access":true,"roles":["LEAD"]}]}"""

        val refused = call(boss, "PATCH", "/api/org/members/$bossId", change)

        assertThat(refused.statusCode()).isEqualTo(409)
        assertThat(refused.json().path("message").asText()).contains("only enabled manager")
        assertThat(users.findByEmail(boss)!!.firstName).isEqualTo("Bea")
        val member = members.findAllByUserIdOrderByCreatedAtAscIdAsc(bossId).singleOrNull()!!
        assertThat(member.isManager).isTrue()
        assertThat(projectMembers.findByProjectIdAndMemberId(web, member.id!!)).isNull()
        val self = call(boss, "PATCH", "/api/org/members/$bossId", """{"enabled":false}""")
        assertThat(self.statusCode()).isEqualTo(409)
        assertThat(self.json().path("message").asText()).isEqualTo("You cannot disable your own account")
    }

    @Test
    fun `a manager becomes a member while another enabled manager is left`() {
        join.join(user(deputy, "Deb", "Deputy"), fixture.acme.id!!, manager = true)

        val response = call(boss, "PATCH", "/api/org/members/${idOf(deputy)}", """{"orgRole":"MEMBER"}""")

        assertThat(response.statusCode()).isEqualTo(200)
        assertThat(response.json().path("orgRole").asText()).isEqualTo("MEMBER")
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(deputy)).singleOrNull()!!.isManager).isFalse()
    }

    /**
     * Disabling an account changes its credentials, so enabling it again lets it back with a new
     * sign-in only — every token made before the disable stays refused.
     */
    @Test
    fun `a disabled account's token opens nothing, and enabling it lets it back with a new sign-in only`() {
        val devId = idOf(dev)
        val before = tokens.accessTokenOf(dev, users)
        val version = users.findByEmail(dev)!!.credentialsVersion

        assertThat(call(boss, "PATCH", "/api/org/members/$devId", """{"enabled":false}""").statusCode()).isEqualTo(200)
        assertThat(users.findByEmail(dev)!!.enabled).isFalse()
        assertThat(call(dev, "GET", "/api/auth/me").statusCode()).isEqualTo(401)

        assertThat(call(boss, "PATCH", "/api/org/members/$devId", """{"enabled":true}""").statusCode()).isEqualTo(200)
        assertThat(call(dev, "GET", "/api/auth/me").statusCode()).isEqualTo(200)
        assertThat(callWith(before, "GET", "/api/auth/me").statusCode()).describedAs("a token made before the disable").isEqualTo(401)
        assertThat(users.findByEmail(dev)!!.credentialsVersion).isEqualTo(version + 1)
    }

    /** "Add person" is gone: people join through invitations — in the seed organization as anywhere else. */
    @Test
    fun `nobody adds a person straight into an organization any more, the seed organization's manager included`() {
        join.join(user(seedMember, "Cleo", "Cloud"), SeedTenancy.ORG_ID, manager = true)
        val body = """{"email":"$newcomer","password":"long-enough","orgRole":"MEMBER"}"""

        assertThat(call(boss, "POST", "/api/org/members", body).statusCode()).isEqualTo(405)
        assertThat(call(seedMember, "POST", "/api/org/members", body).statusCode()).isEqualTo(405)
        assertThat(users.findAllByEmailInAnyCase(newcomer)).isEmpty()
    }

    /** The Members page deletes no account — a platform admin does it on the admin panel's People page. */
    @Test
    fun `the members page deletes no account, a platform admin's request included`() {
        join.join(user(deputy, "Dee", "Deputy", Roles.ADMIN), fixture.acme.id!!, manager = true)
        val devId = idOf(dev)

        assertThat(call(boss, "DELETE", "/api/org/members/$devId/account").statusCode()).isEqualTo(404)
        assertThat(call(deputy, "DELETE", "/api/org/members/$devId/account").statusCode()).isEqualTo(404)

        assertThat(users.findById(devId)).isPresent
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(devId).singleOrNull()).isNotNull()
    }

    @Test
    fun `another organization's person is not found`() {
        val outsiderId = idOf(outsider)

        assertThat(call(boss, "PATCH", "/api/org/members/$outsiderId", """{"orgRole":"MANAGER"}""").statusCode()).isEqualTo(404)
        assertThat(call(boss, "DELETE", "/api/org/members/$outsiderId").statusCode()).isEqualTo(404)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(outsiderId).singleOrNull()!!.isManager).isFalse()
    }

    @Test
    fun `only the organization's managers reach its members, a platform admin who is not one included`() {
        assertThat(call(dev, "GET", "/api/org/members").statusCode()).isEqualTo(403)
        assertThat(call(dev, "PATCH", "/api/org/members/${idOf(dev)}", """{"orgRole":"MANAGER"}""").statusCode()).isEqualTo(403)
        assertThat(call(admin, "GET", "/api/org/members").statusCode()).isEqualTo(403)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(dev)).singleOrNull()!!.isManager).isFalse()
    }

    @Test
    fun `every member reads their organization and what its pages offer yet, and someone in none is refused`() {
        val response = call(dev, "GET", "/api/org")

        assertThat(response.statusCode()).isEqualTo(200)
        val body = response.json()
        assertThat(body.path("slug").asText()).isEqualTo("acme-members")
        assertThat(body.path("name").asText()).isEqualTo("Acme")
        assertThat(body.path("status").asText()).isEqualTo("ACTIVE")
        assertThat(body.path("capabilities").path("invitations").asBoolean()).describedAs("every organization invites").isTrue()
        assertThat(body.path("capabilities").has("removeFromOrganization")).describedAs("Remove and Leave are everyone's").isFalse()
        assertThat(body.path("capabilities").path("qa").asBoolean(true)).describedAs("QA is the seed organization's alone").isFalse()
        assertThat(body.path("capabilities").has("addPerson")).describedAs("Add person is gone").isFalse()
        user(stranger, "Sam", "Stranger")
        assertThat(call(stranger, "GET", "/api/org").statusCode()).isEqualTo(403)
    }

    /**
     * The other side of the QA gate: the seed organization has QA. The UI hides Start QA, the Bugs tab and the QA box
     * where this reads false, so a seed organization answering false would take them from the whole team with every other test
     * still green.
     */
    @Test
    fun `the seed organization's people are offered QA`() {
        join.join(user(seedMember, "Cleo", "Cloud"), SeedTenancy.ORG_ID)

        val response = call(seedMember, "GET", "/api/org")

        assertThat(response.statusCode()).isEqualTo(200)
        val body = response.json()
        assertThat(body.path("id").asText()).isEqualTo(SeedTenancy.ORG_ID.toString())
        assertThat(body.path("capabilities").path("qa").asBoolean(false)).describedAs("QA is the seed organization's").isTrue()
    }

    /** The dev UI calls the API from another origin (cruise-ui/.env): its PATCH needs CORS to allow the method. */
    @Test
    fun `a change from the portal's own origin passes CORS, PATCH included`() {
        val origin = cors.list.first()
        val preflight =
            HttpRequest
                .newBuilder(URI("$base/api/org/members/${idOf(dev)}"))
                .header("Origin", origin)
                .header("Access-Control-Request-Method", "PATCH")
                .header("Access-Control-Request-Headers", "authorization,content-type")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .build()

        val answer = http.send(preflight, HttpResponse.BodyHandlers.ofString())

        assertThat(answer.statusCode()).isEqualTo(200)
        assertThat(answer.headers().firstValue("Access-Control-Allow-Methods").orElse("")).contains("PATCH")
        assertThat(call(boss, "PATCH", "/api/org/members/${idOf(dev)}", """{"firstName":"Dee"}""", origin = origin).statusCode()).isEqualTo(200)
    }

    /**
     * Two managers take MANAGER from each other at the same moment. Each request locks the organization's row before it
     * counts the managers left, so they take turns: a transaction of the test's holds the row until both are seen waiting
     * on it, and when it lets go, one demotes the other, and the second — counting after the first committed — is refused.
     */
    @Test
    fun `two managers demoting each other at once — one wins, the other is refused, and a manager is left`() {
        join.join(user(deputy, "Deb", "Deputy"), fixture.acme.id!!, manager = true)
        val demotions = listOf(boss to idOf(deputy), deputy to idOf(boss))
        val start = CountDownLatch(1)

        val outcomes =
            dataSource.connection.use { holder ->
                holder.autoCommit = false
                holder.prepareStatement("SELECT id FROM organizations WHERE id = ? FOR UPDATE").use {
                    it.setObject(1, fixture.acme.id)
                    it.executeQuery().close()
                }
                val requests =
                    demotions.map { (caller, target) ->
                        pool.submit(
                            Callable {
                                start.await()
                                call(caller, "PATCH", "/api/org/members/$target", """{"orgRole":"MEMBER"}""")
                            },
                        )
                    }
                start.countDown()
                try {
                    await().atMost(Duration.ofSeconds(15)).until { waitingOnOrganizations() == 2L }
                } finally {
                    holder.commit()
                }
                requests.map { it.get(30, TimeUnit.SECONDS) }
            }

        assertThat(outcomes.map { it.statusCode() }).containsExactlyInAnyOrder(200, 409)
        assertThat(
            outcomes
                .single { it.statusCode() == 409 }
                .json()
                .path("message")
                .asText(),
        ).contains("only enabled manager")
        assertThat(members.countEnabledByOrgIdAndRoleName(fixture.acme.id!!, Roles.MANAGER)).isEqualTo(1)
    }

    /** The list is a fixed number of statements however many people there are — none per person. */
    @Test
    fun `listing six people costs no more statements than listing three`() {
        val statistics = entityManagerFactory.unwrap(SessionFactory::class.java).statistics

        fun statementsToList(): Long {
            statistics.clear()
            asBoss { memberService.list() }
            return statistics.prepareStatementCount
        }

        statistics.isStatisticsEnabled = true
        try {
            val three = statementsToList()
            extras.forEach {
                join.join(user(it, "Extra", "Person"), fixture.acme.id!!, projects = mapOf(web to setOf(Roles.DEVELOPER), api to setOf(Roles.QA)))
            }
            assertThat(three).isPositive()
            assertThat(statementsToList()).isEqualTo(three)
        } finally {
            statistics.isStatisticsEnabled = false
        }
    }

    private fun user(
        email: String,
        first: String,
        last: String,
        vararg onAccount: String,
    ): User {
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        return users.save(User(email = email, firstName = first, lastName = last, authProvider = AuthProvider.GOOGLE, roles = held))
    }

    private fun idOf(email: String) = users.findByEmail(email)!!.id!!

    /** A call of [email]'s as the UI makes it: a token of theirs, no project named — and [origin] when it comes from another one. */
    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
        origin: String? = null,
    ): HttpResponse<String> = callWith(tokenOf(email), method, path, body, origin)

    /** A token of [email]'s as a sign-in makes it now: at the account's credentials version. */
    private fun tokenOf(email: String): String = tokens.accessTokenOf(email, users)

    /** A call with access [token], as [call] makes it. */
    private fun callWith(
        token: String,
        method: String,
        path: String,
        body: String? = null,
        origin: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        origin?.let { request.header("Origin", it) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    /** The newest audit row of Bea's [action] in Acme, as stored. */
    private fun auditDetails(action: String): String? =
        audit
            .findFiltered(boss, "members", action, fixture.acme.id, PageRequest.of(0, 1))
            .content
            .single()
            .details

    /** [block] as Bea's request runs it: her rights, Acme with no project named. */
    private fun <T> asBoss(block: () -> T): T {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(boss, null, listOf(SimpleGrantedAuthority("ROLE_${Roles.MANAGER}")))
        return TenantContext.run(Tenant(fixture.acme.id!!, projectId = null), block)
    }

    /** How many connections wait for a lock in a statement on the organizations table: requests blocked on its row. */
    private fun waitingOnOrganizations(): Long =
        JdbcTemplate(dataSource).queryForObject(
            "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query ILIKE '%from organizations%'",
            Long::class.java,
        ) ?: 0L
}
