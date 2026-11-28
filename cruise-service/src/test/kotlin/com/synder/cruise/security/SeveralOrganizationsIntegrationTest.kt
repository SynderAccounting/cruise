package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.configuration.CorsOrigins
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * A real server, real requests with access tokens. Nobody gets a
 * second membership through the portal yet, so the test writes it. Acme has web (A1, the older) and api (A2), Globex has
 * web (B1): the two organizations share the key `web`. Anya joined Acme an hour ago with no role in it — QA in web, LEAD in
 * api — and manages Globex. Org C, with its project ops, is not hers.
 *
 * The application context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class SeveralOrganizationsIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var cors: CorsOrigins

    @Autowired lateinit var transactionManager: PlatformTransactionManager

    private val anya = "several-anya@example.com"

    /** Everyone a test here makes an account for, deleted after each. */
    private val people = mutableListOf(anya)

    private lateinit var fixture: TenancyFixture
    private lateinit var join: TenancyMembers
    private lateinit var orgC: Organization
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val a1 get() = fixture.acmeWeb.projectId!!
    private val a2 get() = fixture.acmeApi.projectId!!
    private val b1 get() = fixture.globexWeb.projectId!!
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "several")
        join = TenancyMembers(members, projectMembers, roles)
        val account = user(anya, "Anya", "Example")
        val inAcme = join.join(account, fixture.acme.id!!, projects = mapOf(a1 to setOf(Roles.QA), a2 to setOf(Roles.LEAD)))
        jdbc.update("UPDATE org_members SET created_at = now() - interval '1 hour' WHERE id = ?", inAcme.id)
        join.join(account, fixture.globex.id!!, manager = true)
        orgC = organizations.save(Organization(slug = "org-c-several", name = "Org C", status = OrganizationStatus.ACTIVE))
        projects.save(Project(orgId = orgC.id!!, key = "ops", name = "Ops", storageKey = "org-c-several-ops"))
    }

    @AfterEach
    fun tearDown() {
        // The audit rows these requests wrote name the organizations: deleting those would leave the rows with none.
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?, ?)", fixture.acme.id, fixture.globex.id, orgC.id)
        jdbc.update("DELETE FROM audit_logs WHERE username IN (${people.joinToString { "?" }})", *people.toTypedArray())
        people.forEach { users.findByEmail(it)?.let(users::delete) }
        organizations.deleteById(orgC.id!!)
        fixture.close()
    }

    /** `/api/auth/me` lists every organization of the person's, and describes the one the request ran in. */
    @Test
    fun `asking who one is lists every organization of theirs, oldest first, and describes the one the request ran in`() {
        val inAcme = me(anya, "X-Cruise-Project" to a2.toString())

        assertThat(inAcme.path("organizations").map { it.path("slug").asText() }).containsExactly(fixture.acme.slug, fixture.globex.slug)
        val (acme, globex) = inAcme.path("organizations").toList()
        assertThat(acme.path("id").asText()).isEqualTo(fixture.acme.id.toString())
        assertThat(acme.path("name").asText()).isEqualTo("Acme")
        assertThat(acme.path("status").asText()).isEqualTo("ACTIVE")
        assertThat(acme.path("manager").asBoolean()).isFalse()
        assertThat(acme.path("projects").map { it.path("key").asText() to it.path("roles").map { r -> r.asText() } })
            .containsExactly("web" to listOf(Roles.QA), "api" to listOf(Roles.LEAD))
        assertThat(globex.path("manager").asBoolean()).isTrue()
        assertThat(globex.path("projects").map { it.path("id").asText() to it.path("roles").size() }).containsExactly(b1.toString() to 0)

        assertThat(inAcme.path("organization").path("id").asText()).isEqualTo(fixture.acme.id.toString())
        assertThat(inAcme.path("organization").path("slug").asText()).isEqualTo(fixture.acme.slug)
        assertThat(inAcme.path("organization").path("manager").asBoolean()).isFalse()
        assertThat(inAcme.path("projects").map { it.path("key").asText() }).containsExactly("web", "api")
        assertThat(inAcme.path("currentProjectId").asText()).isEqualTo(a2.toString())
        assertThat(inAcme.path("roles").map { it.asText() }).contains(Roles.LEAD).doesNotContain(Roles.MANAGER, Roles.QA)

        val inGlobex = me(anya, "X-Cruise-Project" to b1.toString())
        assertThat(inGlobex.path("organization").path("id").asText()).isEqualTo(fixture.globex.id.toString())
        assertThat(inGlobex.path("organization").path("manager").asBoolean()).isTrue()
        assertThat(inGlobex.path("projects").map { it.path("id").asText() }).containsExactly(b1.toString())
        assertThat(inGlobex.path("roles").map { it.asText() }).contains(Roles.MANAGER).doesNotContain(Roles.LEAD, Roles.QA)
        assertThat(inGlobex.path("onboarding").isNull).isTrue()
    }

    /** `X-Cruise-Org` — or `cruiseOrg=` on a link — names the organization a request without a project runs in. */
    @Test
    fun `a request naming an organization of the person's runs in it, by its slug or its id, in any case`() {
        val bySlug = call(anya, "GET", "/api/org", headers = arrayOf("X-Cruise-Org" to fixture.globex.slug.uppercase()))
        val byLink = call(anya, "GET", "/api/org?cruiseOrg=${fixture.globex.id}")
        val blank = call(anya, "GET", "/api/org", headers = arrayOf("X-Cruise-Org" to "  "))

        assertThat(bySlug.statusCode()).isEqualTo(200)
        assertThat(bySlug.json().path("id").asText()).isEqualTo(fixture.globex.id.toString())
        assertThat(byLink.json().path("id").asText()).isEqualTo(fixture.globex.id.toString())
        assertThat(blank.json().path("id").asText()).describedAs("blank names nothing: the oldest membership").isEqualTo(fixture.acme.id.toString())
        assertThat(me(anya, "X-Cruise-Org" to fixture.globex.slug).path("currentProjectId").asText()).isEqualTo(b1.toString())
    }

    /** An organization not theirs, and a key two organizations of theirs share, are refused, naming no organization. */
    @Test
    fun `an organization not the person's and a key of two of theirs are refused with their codes, naming no organization`() {
        val foreign = call(anya, "GET", "/api/org", headers = arrayOf("X-Cruise-Org" to orgC.slug))
        val ambiguous = call(anya, "GET", "/api/org", headers = arrayOf("X-Cruise-Project" to "web"))
        val narrowed = call(anya, "GET", "/api/org", headers = arrayOf("X-Cruise-Project" to "web", "X-Cruise-Org" to fixture.globex.slug))

        assertThat(foreign.statusCode()).isEqualTo(403)
        assertThat(foreign.json().path("code").asText()).isEqualTo("NO_ORGANIZATION_ACCESS")
        assertThat(foreign.body()).doesNotContain("Org C", orgC.slug, orgC.id.toString())
        assertThat(ambiguous.statusCode()).isEqualTo(403)
        assertThat(ambiguous.json().path("code").asText()).isEqualTo("AMBIGUOUS_PROJECT")
        assertThat(ambiguous.body()).doesNotContain("Acme", "Globex")
        assertThat(narrowed.statusCode()).isEqualTo(200)
        assertThat(narrowed.json().path("id").asText()).isEqualTo(fixture.globex.id.toString())
    }

    /** A stale page may still name what is gone: asking who one is runs where a request naming nothing would. */
    @Test
    fun `asking who one is with a stale organization or an ambiguous key answers as a request naming neither`() {
        val foreign = call(anya, "GET", "/api/auth/me", headers = arrayOf("X-Cruise-Org" to orgC.slug))
        val ambiguous = call(anya, "GET", "/api/auth/me", headers = arrayOf("X-Cruise-Project" to "web"))

        for (answer in listOf(foreign, ambiguous)) {
            assertThat(answer.statusCode()).isEqualTo(200)
            assertThat(
                answer
                    .json()
                    .path("organization")
                    .path("id")
                    .asText(),
            ).isEqualTo(fixture.acme.id.toString())
            assertThat(answer.json().path("currentProjectId").asText()).isEqualTo(a1.toString())
        }
    }

    /**
     * The UI names the organization of its page in every request, asking who one is included: an organization the
     * person has just lost — removed from it, or from every one — still lets that question be answered, as one naming none.
     */
    @Test
    fun `asking who one is naming an organization the person just lost answers as a request naming none`() {
        members.delete(members.findByOrgIdAndUserId(fixture.globex.id!!, idOf(anya))!!)

        val lostOne = call(anya, "GET", "/api/auth/me", headers = arrayOf("X-Cruise-Org" to fixture.globex.id.toString()))

        assertThat(lostOne.statusCode()).describedAs(lostOne.body()).isEqualTo(200)
        assertThat(lostOne.json().path("organizations").map { it.path("slug").asText() }).containsExactly(fixture.acme.slug)
        assertThat(call(anya, "GET", "/api/org", headers = arrayOf("X-Cruise-Org" to fixture.globex.id.toString())).json().path("code").asText())
            .describedAs("anything else is refused")
            .isEqualTo("NO_ORGANIZATION_ACCESS")

        members.delete(members.findByOrgIdAndUserId(fixture.acme.id!!, idOf(anya))!!)
        val lostAll = call(anya, "GET", "/api/auth/me", headers = arrayOf("X-Cruise-Org" to fixture.acme.id.toString()))

        assertThat(lostAll.statusCode()).describedAs(lostAll.body()).isEqualTo(200)
        assertThat(lostAll.json().path("organizations").size()).isZero()
        assertThat(lostAll.json().path("organization").isNull).isTrue()
    }

    /**
     * A suspended organization does not keep the person out of an active one. With every organization of theirs
     * suspended, asking who one is answers as nobody, describing the organization of the project they opened last.
     */
    @Test
    fun `with one organization suspended the request runs in the other, and with both, asking who one is answers as nobody`() {
        suspend(fixture.acme)

        assertThat(me(anya).path("organization").path("id").asText()).isEqualTo(fixture.globex.id.toString())
        val refused = call(anya, "GET", "/api/org", headers = arrayOf("X-Cruise-Project" to a1.toString()))
        assertThat(refused.statusCode()).isEqualTo(403)
        assertThat(refused.json().path("code").asText()).isEqualTo("ORG_NOT_ACTIVE")
        assertThat(refused.json().path("message").asText()).isEqualTo("Acme is suspended")

        suspend(fixture.globex)
        users.updateLastProjectId(anya, b1)
        val asNobody = call(anya, "GET", "/api/auth/me")

        assertThat(asNobody.statusCode()).isEqualTo(200)
        val body = asNobody.json()
        assertThat(body.path("currentProjectId").isNull).isTrue()
        assertThat(body.path("roles").map { it.asText() }).doesNotContain(Roles.MANAGER, Roles.LEAD, Roles.QA)
        assertThat(
            body.path("organization").path("id").asText(),
        ).describedAs("the last project's organization").isEqualTo(fixture.globex.id.toString())
        assertThat(body.path("organizations").map { it.path("slug").asText() to it.path("status").asText() })
            .containsExactly(fixture.acme.slug to "SUSPENDED", fixture.globex.slug to "SUSPENDED")
        assertThat(body.path("onboarding").isNull).describedAs("a member is told of no onboarding").isTrue()
    }

    /** The dev UI calls the API from another origin (cruise-ui/.env): its requests may carry the organization's header. */
    @Test
    fun `a request from the portal's own origin may name an organization, CORS allowing its header`() {
        val origin = cors.list.first()
        val preflight =
            HttpRequest
                .newBuilder(URI("$base/api/org"))
                .header("Origin", origin)
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "authorization,x-cruise-org")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                .build()

        val answer = http.send(preflight, HttpResponse.BodyHandlers.ofString())

        assertThat(answer.statusCode()).isEqualTo(200)
        assertThat(
            answer
                .headers()
                .firstValue("Access-Control-Allow-Headers")
                .orElse("")
                .lowercase(),
        ).contains("x-cruise-org")
    }

    /** The Members page of an organization shows a person's place in it alone. */
    @Test
    fun `each organization's members page shows the person's place in that organization alone`() {
        val bea = acmeManager()

        val inAcme = members(bea).getValue(anya)
        val inGlobex = members(anya, "X-Cruise-Org" to fixture.globex.slug).getValue(anya)

        assertThat(inAcme.path("orgRole").asText()).isEqualTo("MEMBER")
        assertThat(inAcme.path("projects").map { it.path("projectId").asText() to it.path("roles").map { r -> r.asText() } })
            .containsExactly(a1.toString() to listOf(Roles.QA), a2.toString() to listOf(Roles.LEAD))
        assertThat(inGlobex.path("orgRole").asText()).isEqualTo("MANAGER")
        assertThat(inGlobex.path("projects").size()).isZero()
    }

    /** Taken out of one organization, the person keeps the other; the last project goes only when it was the first's. */
    @Test
    fun `removed from one organization, the person keeps the other, and a last project there`() {
        val bea = acmeManager()
        users.updateLastProjectId(anya, b1)

        val removed = call(bea, "DELETE", "/api/org/members/${idOf(anya)}")

        assertThat(removed.statusCode()).describedAs(removed.body()).isEqualTo(204)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(anya)).map { it.orgId }).containsExactly(fixture.globex.id)
        assertThat(users.findByEmail(anya)!!.lastProjectId).isEqualTo(b1)
        val after = me(anya)
        assertThat(after.path("organizations").map { it.path("slug").asText() }).containsExactly(fixture.globex.slug)
        assertThat(after.path("currentProjectId").asText()).isEqualTo(b1.toString())
    }

    /** Leaving one organization clears a last project of that organization's, and leaves the other membership be. */
    @Test
    fun `leaving one organization clears its last project there, and keeps the other`() {
        acmeManager()
        users.updateLastProjectId(anya, a2)

        val left = call(anya, "DELETE", "/api/org/membership", headers = arrayOf("X-Cruise-Org" to fixture.acme.slug))

        assertThat(left.statusCode()).describedAs(left.body()).isEqualTo(204)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(anya)).map { it.orgId }).containsExactly(fixture.globex.id)
        assertThat(users.findByEmail(anya)!!.lastProjectId).isNull()
        assertThat(organizations.findById(fixture.acme.id!!).orElseThrow().status).describedAs("Bea is left").isEqualTo(OrganizationStatus.ACTIVE)
        assertThat(me(anya).path("organization").path("id").asText()).isEqualTo(fixture.globex.id.toString())
    }

    /**
     * An account's name is its own in every organization of theirs, so a manager of one renames nobody who belongs
     * to another too — the whole change is refused, and the refusal names no organization. One in theirs alone, as before.
     */
    @Test
    fun `a manager renames nobody who belongs to another organization too, and the refused change writes nothing`() {
        val bea = acmeManager()
        val dana = user("several-dana@example.com", "Dana", "Lee")
        join.join(dana, fixture.acme.id!!, projects = mapOf(a1 to setOf(Roles.DEVELOPER)))
        val change = """{"firstName":"Renamed","projects":[{"projectId":"$a1","access":false}]}"""

        val refused = call(bea, "PATCH", "/api/org/members/${idOf(anya)}", change)

        assertThat(refused.statusCode()).isEqualTo(409)
        assertThat(refused.json().path("code").asText()).isEqualTo("SHARED_ACCOUNT")
        assertThat(refused.json().path("message").asText()).isEqualTo("Only Anya Example can change their name now — in their profile")
        assertThat(refused.body()).doesNotContain("Globex")
        assertThat(users.findByEmail(anya)!!.firstName).isEqualTo("Anya")
        assertThat(projectMembers.findByMemberId(members.findByOrgIdAndUserId(fixture.acme.id!!, idOf(anya))!!.id!!).map { it.projectId })
            .describedAs("the access change refused with it")
            .containsExactlyInAnyOrder(a1, a2)

        val sameName =
            call(bea, "PATCH", "/api/org/members/${idOf(anya)}", """{"firstName":"Anya","projects":[{"projectId":"$a1","access":false}]}""")
        assertThat(sameName.statusCode()).describedAs("no new name: nothing to refuse").isEqualTo(200)
        val renamed = call(bea, "PATCH", "/api/org/members/${idOf("several-dana@example.com")}", """{"firstName":"Dee"}""")
        assertThat(renamed.statusCode()).isEqualTo(200)
        assertThat(users.findByEmail("several-dana@example.com")!!.firstName).isEqualTo("Dee")
    }

    /**
     * An account disabled on one organization's Members page is disabled in all of theirs, so a manager who is no
     * platform admin disables nobody who belongs to another organization too — the whole change is refused, naming no
     * organization; removing them is the manager's way. One in theirs alone, as before.
     */
    @Test
    fun `a manager who is no platform admin disables nobody who belongs to another organization too, and writes nothing`() {
        val bea = acmeManager()
        val dana = user("several-dana@example.com", "Dana", "Lee")
        join.join(dana, fixture.acme.id!!, projects = mapOf(a1 to setOf(Roles.DEVELOPER)))

        val refused = call(bea, "PATCH", "/api/org/members/${idOf(anya)}", """{"enabled":false,"projects":[{"projectId":"$a1","access":false}]}""")

        assertThat(refused.statusCode()).isEqualTo(409)
        assertThat(refused.json().path("code").asText()).isEqualTo("SHARED_ACCOUNT")
        assertThat(refused.json().path("message").asText())
            .isEqualTo("Only a platform admin can disable Anya Example's account — remove them from the organization instead")
        assertThat(refused.body()).doesNotContain("Globex")
        assertThat(users.findByEmail(anya)!!.enabled).isTrue()
        assertThat(projectMembers.findByMemberId(members.findByOrgIdAndUserId(fixture.acme.id!!, idOf(anya))!!.id!!).map { it.projectId })
            .describedAs("the access change refused with it")
            .containsExactlyInAnyOrder(a1, a2)

        val alone = call(bea, "PATCH", "/api/org/members/${dana.id}", """{"enabled":false}""")
        assertThat(alone.statusCode()).describedAs(alone.body()).isEqualTo(200)
        assertThat(users.findByEmail(dana.email)!!.enabled).isFalse()
    }

    /**
     * An account is enabled in every organization of theirs at once, so a manager who is no platform
     * admin enables nobody who belongs to another organization too — a platform admin's disable stays — and the whole
     * change is refused, naming no organization. One in theirs alone, as before; a platform admin who manages Acme, as before.
     */
    @Test
    fun `a manager who is no platform admin enables nobody who belongs to another organization too, and writes nothing`() {
        val bea = acmeManager()
        val dana = user("several-dana@example.com", "Dana", "Lee")
        join.join(dana, fixture.acme.id!!, projects = mapOf(a1 to setOf(Roles.DEVELOPER)))
        users.disable(idOf(anya), Instant.now(), byPlatform = false)
        users.disable(dana.id!!, Instant.now(), byPlatform = false)

        val refused = call(bea, "PATCH", "/api/org/members/${idOf(anya)}", """{"enabled":true,"projects":[{"projectId":"$a1","access":false}]}""")

        assertThat(refused.statusCode()).describedAs(refused.body()).isEqualTo(409)
        assertThat(refused.json().path("code").asText()).isEqualTo("SHARED_ACCOUNT")
        assertThat(refused.json().path("message").asText()).isEqualTo("Only a platform admin can enable Anya Example's account")
        assertThat(refused.body()).doesNotContain("Globex")
        assertThat(users.findByEmail(anya)!!.enabled).isFalse()
        assertThat(projectMembers.findByMemberId(members.findByOrgIdAndUserId(fixture.acme.id!!, idOf(anya))!!.id!!).map { it.projectId })
            .describedAs("the access change refused with it")
            .containsExactlyInAnyOrder(a1, a2)

        val alone = call(bea, "PATCH", "/api/org/members/${dana.id}", """{"enabled":true}""")
        assertThat(alone.statusCode()).describedAs(alone.body()).isEqualTo(200)
        assertThat(users.findByEmail(dana.email)!!.enabled).isTrue()

        users.save(users.findByEmail(bea)!!.also { it.roles += requireNotNull(roles.findByName(Roles.ADMIN)) })
        val byAdmin = call(bea, "PATCH", "/api/org/members/${idOf(anya)}", """{"enabled":true}""")
        assertThat(byAdmin.statusCode()).describedAs(byAdmin.body()).isEqualTo(200)
        assertThat(users.findByEmail(anya)!!.enabled).isTrue()
    }

    /**
     * Under a race: an invitation's accept takes the person's account row and then makes their membership. A manager's
     * change of them takes the same row after the organization's, before its checks — so it waits for an accept under way,
     * and its checks see the membership it made: the rename is refused as one of a person in another organization too.
     */
    @Test
    fun `a manager's change waits for an accept under way and then sees the organization it made`() {
        val bea = acmeManager()
        val dana = user("several-dana@example.com", "Dana", "Lee")
        join.join(dana, fixture.acme.id!!, projects = mapOf(a1 to setOf(Roles.DEVELOPER)))
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val accept =
                pool.submit {
                    TransactionTemplate(transactionManager).executeWithoutResult {
                        users.lockById(dana.id!!)
                        join.join(dana, orgC.id!!)
                        locked.countDown()
                        release.await(30, TimeUnit.SECONDS)
                    }
                }
            assertThat(locked.await(30, TimeUnit.SECONDS)).isTrue()
            val change = pool.submit(Callable { call(bea, "PATCH", "/api/org/members/${dana.id}", """{"firstName":"Dee"}""") })
            awaitLockWaitOrDone(change)
            release.countDown()
            accept.get(30, TimeUnit.SECONDS)
            val answer = change.get(30, TimeUnit.SECONDS)

            assertThat(answer.statusCode()).describedAs(answer.body()).isEqualTo(409)
            assertThat(answer.json().path("code").asText()).isEqualTo("SHARED_ACCOUNT")
            assertThat(users.findByEmail(dana.email)!!.firstName).isEqualTo("Dana")
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    /**
     * A manager changes people of their organization alone: anyone else is not found (404) before any row is locked — an
     * organization of a stranger's, held by a change of its own, keeps the manager's request waiting for nothing.
     */
    @Test
    fun `a person not in the manager's organization is not found, and no organization of theirs is locked for it`() {
        val bea = acmeManager()
        val sam = user("several-sam@example.com", "Sam", "Stranger")
        join.join(sam, orgC.id!!)
        val pool = Executors.newSingleThreadExecutor()
        dataSource.connection.use { holder ->
            holder.autoCommit = false
            try {
                holder.prepareStatement("SELECT id FROM organizations WHERE id = ? FOR UPDATE").use {
                    it.setObject(1, orgC.id)
                    it.executeQuery().close()
                }
                val change = pool.submit(Callable { call(bea, "PATCH", "/api/org/members/${sam.id}", """{"enabled":false}""") })

                val answer = change.get(10, TimeUnit.SECONDS)

                assertThat(answer.statusCode()).describedAs(answer.body()).isEqualTo(404)
                assertThat(answer.body()).doesNotContain("Org C")
            } finally {
                holder.rollback()
                pool.shutdownNow()
            }
        }
        assertThat(users.findByEmail(sam.email)!!.enabled).isTrue()
    }

    /**
     * A platform admin who manages Acme may disable Anya from its Members page — but not while she is the only enabled
     * manager of another organization of hers that has other members. The refusal names no organization.
     */
    @Test
    fun `a platform admin disables nobody who is the only enabled manager of another organization with other members`() {
        val bea = acmeManager()
        users.save(users.findByEmail(bea)!!.also { it.roles += requireNotNull(roles.findByName(Roles.ADMIN)) })
        val otto = user("several-otto@example.com", "Otto", "Out")
        join.join(otto, fixture.globex.id!!, projects = mapOf(b1 to setOf(Roles.DEVELOPER)))

        val refused = call(bea, "PATCH", "/api/org/members/${idOf(anya)}", """{"enabled":false}""")

        assertThat(refused.statusCode()).isEqualTo(409)
        assertThat(refused.json().path("message").asText())
            .isEqualTo("$anya is the only enabled manager of another organization of theirs — someone else has to manage it first")
        assertThat(refused.body()).doesNotContain("Globex")
        assertThat(users.findByEmail(anya)!!.enabled).isTrue()

        members.delete(members.findByOrgIdAndUserId(fixture.globex.id!!, otto.id!!)!!)
        val alone = call(bea, "PATCH", "/api/org/members/${idOf(anya)}", """{"enabled":false}""")
        assertThat(alone.statusCode()).describedAs("Globex has no one else: as the People page has it").isEqualTo(200)
        assertThat(users.findByEmail(anya)!!.enabled).isFalse()
    }

    /** The People page lists an account once, with every organization of its, and its filters find it once. */
    @Test
    fun `the people page lists the person once with both organizations, and its organization filter finds them once`() {
        val ada = platformAdmin()

        val all = people(ada, "q=several-anya")
        val byAcme = people(ada, "q=several-&org=${fixture.acme.id}")
        val byGlobex = people(ada, "q=several-anya&org=${fixture.globex.id}")
        val inNone = people(ada, "q=several-anya&org=none")

        assertThat(all.path("total").asLong()).isEqualTo(1)
        val anyaRow = all.path("items").single()
        assertThat(anyaRow.path("organizations").map { it.path("name").asText() to it.path("manager").asBoolean() })
            .containsExactly("Acme" to false, "Globex" to true)
        assertThat(anyaRow.path("organization").path("name").asText()).describedAs("the oldest").isEqualTo("Acme")
        assertThat(byAcme.path("items").map { it.path("email").asText() }).containsExactly(anya)
        assertThat(byAcme.path("total").asLong()).isEqualTo(1)
        assertThat(byGlobex.path("total").asLong()).isEqualTo(1)
        assertThat(inNone.path("total").asLong()).isZero()
        assertThat(inNone.path("items").size()).isZero()
    }

    /** The platform's guard counts every organization of the account, and names the one it keeps a manager for. */
    @Test
    fun `a platform admin disables nobody who is the only enabled manager of any of their organizations with other members`() {
        val ada = platformAdmin()
        acmeManager()
        join.join(user("several-otto@example.com", "Otto", "Out"), fixture.globex.id!!, projects = mapOf(b1 to setOf(Roles.DEVELOPER)))
        val message =
            "$anya is the only enabled manager of Globex, which has other members: make someone else its manager first, or suspend " +
                "the organization."

        val refused = call(ada, "PUT", "/api/admin/people/${idOf(anya)}/enabled", """{"enabled":false}""")

        assertThat(refused.statusCode()).isEqualTo(409)
        assertThat(refused.json().path("code").asText()).isEqualTo("LAST_MANAGER")
        assertThat(refused.json().path("message").asText()).isEqualTo(message)
        assertThat(users.findByEmail(anya)!!.enabled).isTrue()
        val row = people(ada, "q=several-anya").path("items").single()
        assertThat(row.path("can").path("disable").asBoolean()).isFalse()
        assertThat(row.path("blocked").path("disable").asText()).isEqualTo(message)
        assertThat(row.path("blocked").path("delete").asText()).isEqualTo(message)
    }

    /** Deleting the account lets go of each organization, and closes the one it was the only member of. */
    @Test
    fun `deleting the account closes the organization it was the only member of, and lets go of the other`() {
        val ada = platformAdmin()
        acmeManager()
        assertThat(
            people(ada, "q=several-anya")
                .path("items")
                .single()
                .path("soleMemberOfAll")
                .map { it.asText() },
        ).containsExactly("Globex")

        val deleted = call(ada, "DELETE", "/api/admin/people/${idOf(anya)}?confirm=$anya")

        assertThat(deleted.statusCode()).describedAs(deleted.body()).isEqualTo(200)
        assertThat(deleted.json().path("organizationClosed").asBoolean()).isTrue()
        assertThat(deleted.json().path("consequences").asText()).startsWith("In Acme: ").contains("In Globex: ", "so it is closed")
        assertThat(users.findByEmail(anya)).isNull()
        assertThat(organizations.findById(fixture.globex.id!!).orElseThrow().status).isEqualTo(OrganizationStatus.ARCHIVED)
        assertThat(organizations.findById(fixture.acme.id!!).orElseThrow().status).isEqualTo(OrganizationStatus.ACTIVE)
        assertThat(members.countByOrgId(fixture.acme.id!!)).describedAs("Bea").isEqualTo(1)
    }

    /**
     * Actions on accounts that share organizations take those organizations' rows in one order — the People page's
     * and the Members page's alike — so they run at once without waiting on each other for good.
     */
    @Test
    fun `disables of people who share both organizations run at once without a deadlock`() {
        val ada = platformAdmin()
        val bea = acmeManager()
        join.join(users.findByEmail(bea)!!, fixture.globex.id!!, manager = true)
        // Only a platform admin disables, on a Members page, a person who belongs to another organization too.
        users.save(users.findByEmail(bea)!!.also { it.roles += requireNotNull(roles.findByName(Roles.ADMIN)) })
        val otto = user("several-otto@example.com", "Otto", "Out")
        val cleo = user("several-cleo@example.com", "Cleo", "Both")
        for (person in listOf(otto, cleo)) {
            join.join(person, fixture.globex.id!!, projects = mapOf(b1 to setOf(Roles.DEVELOPER)))
            join.join(person, fixture.acme.id!!, projects = mapOf(a1 to setOf(Roles.DEVELOPER)))
        }
        val actions =
            listOf(
                { call(ada, "PUT", "/api/admin/people/${idOf(anya)}/enabled", """{"enabled":false}""") },
                { call(ada, "PUT", "/api/admin/people/${otto.id}/enabled", """{"enabled":false}""") },
                {
                    call(
                        bea,
                        "PATCH",
                        "/api/org/members/${cleo.id}",
                        """{"enabled":false}""",
                        headers = arrayOf("X-Cruise-Org" to fixture.globex.slug),
                    )
                },
            )
        val pool = Executors.newFixedThreadPool(actions.size)
        try {
            val start = CountDownLatch(1)
            val calls =
                actions.map { action ->
                    pool.submit(
                        Callable {
                            start.await()
                            action()
                        },
                    )
                }
            start.countDown()
            val answers = calls.map { it.get(60, TimeUnit.SECONDS) }

            assertThat(answers.map { it.statusCode() }).describedAs(answers.map { it.body() }.toString()).containsOnly(200)
        } finally {
            pool.shutdownNow()
        }
        assertThat(listOf(anya, otto.email, cleo.email).map { users.findByEmail(it)!!.enabled }).containsOnly(false)
    }

    /** Ada, a platform admin in no organization. */
    private fun platformAdmin(): String {
        val ada = "several-ada@example.com"
        user(ada, "Ada", "Admin").also { it.roles += requireNotNull(roles.findByName(Roles.ADMIN)) }.let(users::save)
        return ada
    }

    /** One page of the platform admin panel's People list, as [admin] asks for it with [query]. */
    private fun people(
        admin: String,
        query: String,
    ): JsonNode {
        val response = call(admin, "GET", "/api/admin/people?$query")
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        return response.json()
    }

    /** Waits — 30 seconds at most — until a statement of this database waits for a lock, or [request] is answered. */
    private fun awaitLockWaitOrDone(request: Future<*>) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        val waiting = "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'"
        while (!request.isDone && jdbc.queryForObject(waiting, Long::class.java)!! == 0L) {
            check(System.nanoTime() < until) { "Nothing waited for a lock" }
            Thread.sleep(20)
        }
    }

    /** Bea, Acme's manager. */
    private fun acmeManager(): String {
        val bea = "several-bea@example.com"
        join.join(user(bea, "Bea", "Boss"), fixture.acme.id!!, manager = true)
        return bea
    }

    /** The members page of the organization [email]'s request runs in, by address. */
    private fun members(
        email: String,
        vararg headers: Pair<String, String>,
    ): Map<String, JsonNode> {
        val response = call(email, "GET", "/api/org/members", headers = arrayOf(*headers))
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        return response.json().path("members").associateBy { it.path("email").asText() }
    }

    private fun idOf(email: String) = users.findByEmail(email)!!.id!!

    private fun suspend(organization: Organization) {
        organizations.save(organizations.findById(organization.id!!).orElseThrow().apply { status = OrganizationStatus.SUSPENDED })
    }

    private fun user(
        email: String,
        first: String,
        last: String,
    ): User {
        if (email !in people) people += email
        val held = mutableSetOf(requireNotNull(roles.findByName(Roles.USER)))
        return users.save(User(email = email, firstName = first, lastName = last, authProvider = AuthProvider.GOOGLE, roles = held))
    }

    private fun me(
        email: String,
        vararg headers: Pair<String, String>,
    ): JsonNode {
        val response = call(email, "GET", "/api/auth/me", headers = arrayOf(*headers))
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
        return response.json()
    }

    /** A call of [email]'s: a token of theirs, and the [headers] given — none names a project unless one is given. */
    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
        headers: Array<Pair<String, String>> = emptyArray(),
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        headers.forEach { (name, value) -> request.header(name, value) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())
}
