package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.domain.AgentStatus
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.dto.UpdateMemberRequest
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.AdminPeopleService
import com.synder.cruise.security.service.AdminRefusal
import com.synder.cruise.security.service.MemberService
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.InvitationStatus
import com.synder.cruise.tenancy.domain.OrgInvitation
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles

/**
 * The People page's actions over HTTP: disable and enable, make and remove a platform admin, delete
 * an account — each guard, each effect, each audited in the platform's log with the account's organization as its target —
 * and the last-admin guard holding when two admins remove each other at once. Ada is a platform ADMIN in no organization.
 * Acme: Bea manages it, Cal is a disabled member. Globex: Gil manages it, Dan is a member. Eve and Fay are in none — Eve a
 * Google account, Fay an unconfirmed one. Solo is the only member of Initech. The context is AdminOrganizationsIntegrationTest's.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class AdminPeopleActionsIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var invitations: OrgInvitationRepository

    @Autowired lateinit var tasks: DeliveryTaskRepository

    @Autowired lateinit var agents: DeliveryAgentRepository

    @Autowired lateinit var adminPeopleService: AdminPeopleService

    @Autowired lateinit var memberService: MemberService

    @Autowired lateinit var dataSource: DataSource

    private val ada = "admin-actions-ada@platform.example"
    private val bea = "admin-actions-bea@acme.example"
    private val cal = "admin-actions-cal@acme.example"
    private val gil = "admin-actions-gil@globex.example"
    private val dan = "admin-actions-dan@globex.example"
    private val eve = "admin-actions-eve@nowhere.example"
    private val fay = "admin-actions-fay@nowhere.example"
    private val solo = "admin-actions-solo@initech.example"
    private val keeper = "admin-actions-keeper@hooli.example"
    private val everyone = listOf(ada, bea, cal, gil, dan, eve, fay, solo, keeper, "admin-actions-hal@acme.example")

    private lateinit var fixture: TenancyFixture
    private lateinit var initech: Organization
    private lateinit var initechWeb: Project
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "admin-actions")
        initech = organizations.save(Organization(slug = "initech-admin-actions", name = "Initech", status = OrganizationStatus.ACTIVE))
        initechWeb = projects.save(Project(orgId = initech.id!!, key = "web", name = "Web", storageKey = "initech-admin-actions-web"))
        val join = TenancyMembers(members, projectMembers, roles)
        user(ada, Roles.ADMIN)
        join.join(user(bea), fixture.acme.id!!, manager = true)
        join.join(user(cal, enabled = false), fixture.acme.id!!)
        join.join(user(gil), fixture.globex.id!!, manager = true)
        join.join(user(dan), fixture.globex.id!!, projects = mapOf(fixture.globexWeb.projectId!! to setOf(Roles.DEVELOPER)))
        user(eve)
        user(fay, google = false)
        join.join(user(solo), initech.id!!, manager = true)
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        jdbc.update("DELETE FROM audit_logs WHERE username IN (${everyone.joinToString { "?" }})", *everyone.toTypedArray())
        everyone.forEach { users.findByEmail(it)?.let(users::delete) }
        organizations.deleteById(initech.id!!)
        fixture.close()
    }

    @Test
    fun `disabling an account ends its tokens, enabling it lets it sign in again, and both are audited`() {
        val evesToken = tokens.accessTokenOf(eve, users)
        assertThat(call(evesToken, "GET", "/api/auth/me").statusCode()).isEqualTo(200)

        val disabled = call(ada, "PUT", "/api/admin/people/${idOf(eve)}/enabled", """{"enabled":false}""")

        assertThat(disabled.statusCode()).describedAs(disabled.body()).isEqualTo(200)
        assertThat(disabled.json().path("enabled").asBoolean()).isFalse()
        assertThat(
            disabled
                .json()
                .path("can")
                .path("enable")
                .asBoolean(),
        ).isTrue()
        assertThat(call(evesToken, "GET", "/api/auth/me").statusCode()).describedAs("its token ended").isEqualTo(401)
        val enabled = call(ada, "PUT", "/api/admin/people/${idOf(eve)}/enabled", """{"enabled":true}""")
        assertThat(enabled.statusCode()).isEqualTo(200)
        assertThat(enabled.json().path("enabled").asBoolean()).isTrue()
        assertThat(call(eve, "GET", "/api/auth/me").statusCode()).isEqualTo(200)
        assertThat(audit("disable-account")).containsEntry("org_id", null).containsEntry("module", "platform")
        assertThat(audit("disable-account")["details"] as String).contains("Disabled the account of $eve")
        assertThat(audit("enable-account")["details"] as String).contains("Enabled the account of $eve")

        val gilsDisable = call(ada, "PUT", "/api/admin/people/${idOf(gil)}/enabled", """{"enabled":false}""")
        assertThat(gilsDisable.statusCode()).describedAs("Globex's only enabled manager, Dan in it too").isEqualTo(409)
        assertThat(gilsDisable.json().path("code").asText()).isEqualTo("LAST_MANAGER")
        assertThat(targetOf("disable-account", "FAILURE")).isEqualTo(fixture.globex.id.toString())
        val own = call(ada, "PUT", "/api/admin/people/${idOf(ada)}/enabled", """{"enabled":false}""")
        assertThat(own.statusCode()).isEqualTo(409)
        assertThat(own.json().path("code").asText()).isEqualTo("SELF")
        assertThat(call(ada, "PUT", "/api/admin/people/${idOf(eve)}/enabled", "{}").statusCode()).isEqualTo(400)
        assertThat(call(ada, "PUT", "/api/admin/people/${UUID.randomUUID()}/enabled", """{"enabled":false}""").statusCode()).isEqualTo(404)
    }

    /** Security review of 16 November: a manager may not undo a platform admin's disable — their own disable they may. */
    @Test
    fun `an account a platform admin disabled is enabled again by a platform admin only`() {
        assertThat(call(ada, "PUT", "/api/admin/people/${idOf(dan)}/enabled", """{"enabled":false}""").statusCode()).isEqualTo(200)
        val listed = call(gil, "GET", "/api/org/members").json().path("members").single { it.path("email").asText() == dan }
        assertThat(listed.path("disabledByPlatform").asBoolean()).isTrue()

        val byManager = call(gil, "PATCH", "/api/org/members/${idOf(dan)}", """{"enabled":true}""")

        assertThat(byManager.statusCode()).describedAs(byManager.body()).isEqualTo(409)
        assertThat(byManager.json().path("code").asText()).isEqualTo("PLATFORM_DISABLED")
        assertThat(byManager.json().path("message").asText())
            .isEqualTo("A platform admin disabled Act Ion's account — only a platform admin can enable it again")
        assertThat(users.findByEmail(dan)!!.enabled).isFalse()

        assertThat(call(ada, "PUT", "/api/admin/people/${idOf(dan)}/enabled", """{"enabled":true}""").statusCode()).isEqualTo(200)
        assertThat(call(gil, "PATCH", "/api/org/members/${idOf(dan)}", """{"enabled":false}""").statusCode()).isEqualTo(200)
        val listedAgain = call(gil, "GET", "/api/org/members").json().path("members").single { it.path("email").asText() == dan }
        assertThat(listedAgain.path("disabledByPlatform").asBoolean()).describedAs("the manager's own disable").isFalse()
        assertThat(call(gil, "PATCH", "/api/org/members/${idOf(dan)}", """{"enabled":true}""").statusCode()).isEqualTo(200)

        // Disabled by the manager first, then by a platform admin: the platform's decision is recorded all the same.
        assertThat(call(gil, "PATCH", "/api/org/members/${idOf(dan)}", """{"enabled":false}""").statusCode()).isEqualTo(200)
        assertThat(call(ada, "PUT", "/api/admin/people/${idOf(dan)}/enabled", """{"enabled":false}""").statusCode()).isEqualTo(200)
        assertThat(call(gil, "PATCH", "/api/org/members/${idOf(dan)}", """{"enabled":true}""").statusCode()).isEqualTo(409)
    }

    @Test
    fun `a platform admin is made only of an enabled, verified account confirmed by its email, and a removed one loses the panel at once`() {
        fun grant(
            email: String,
            confirm: String,
        ) = call(ada, "PUT", "/api/admin/people/${idOf(email)}/platform-admin", """{"admin":true,"confirm":"$confirm"}""")

        assertThat(grant(cal, cal).let { it.statusCode() to it.json().path("code").asText() }).isEqualTo(409 to "DISABLED")
        assertThat(grant(fay, fay).let { it.statusCode() to it.json().path("code").asText() }).isEqualTo(409 to "NOT_VERIFIED")
        assertThat(grant(eve, "someone@else.example").let { it.statusCode() to it.json().path("code").asText() })
            .isEqualTo(400 to "CONFIRMATION_MISMATCH")
        val evesToken = tokens.accessTokenOf(eve, users)
        assertThat(call(evesToken, "GET", "/api/admin/people").statusCode()).isEqualTo(403)

        val granted = grant(eve, " ${eve.uppercase()} ")

        assertThat(granted.statusCode()).describedAs(granted.body()).isEqualTo(200)
        assertThat(granted.json().path("platformAdmin").asBoolean()).isTrue()
        assertThat(call(evesToken, "GET", "/api/admin/people").statusCode()).describedAs("the same token, the role read per request").isEqualTo(200)
        val revoked = call(ada, "PUT", "/api/admin/people/${idOf(eve)}/platform-admin", """{"admin":false}""")
        assertThat(revoked.statusCode()).isEqualTo(200)
        assertThat(revoked.json().path("platformAdmin").asBoolean()).isFalse()
        assertThat(call(evesToken, "GET", "/api/admin/people").statusCode()).describedAs("lost at the next request").isEqualTo(403)
        assertThat(audit("grant-platform-admin")["details"] as String).contains("Made $eve a platform admin")
        assertThat(audit("revoke-platform-admin")["details"] as String).contains("Removed platform admin from $eve")
        assertThat(audit("revoke-platform-admin")["org_id"]).isNull()
    }

    @Test
    fun `the last enabled platform admin keeps the role, and one's own goes while another stays`() {
        withNoOtherAdmins {
            val alone = call(ada, "PUT", "/api/admin/people/${idOf(ada)}/platform-admin", """{"admin":false}""")
            assertThat(alone.statusCode()).isEqualTo(409)
            assertThat(alone.json().path("code").asText()).isEqualTo("LAST_ADMIN")
            assertThat(alone.json().path("message").asText()).isEqualTo("The last platform admin can't be removed.")
            val listed = call(ada, "GET", "/api/admin/people?q=$ada").json().path("items").single()
            assertThat(listed.path("can").path("removeAdmin").asBoolean()).isFalse()
            assertThat(listed.path("blocked").path("removeAdmin").asText()).isEqualTo("The last platform admin can't be removed.")

            grant(eve)
            val own = call(ada, "PUT", "/api/admin/people/${idOf(ada)}/platform-admin", """{"admin":false}""")
            assertThat(own.statusCode()).describedAs(own.body()).isEqualTo(200)
            assertThat(call(ada, "GET", "/api/admin/people").statusCode()).isEqualTo(403)
        }
    }

    /**
     * Two admins removing each other at once take turns on the ADMIN role's row: the second counts what the first left. Both
     * are seen waiting for that row — held by the test meanwhile — before either goes on, so they overlap every run.
     */
    @Test
    fun `two admins removing each other at once leave one`() {
        withNoOtherAdmins {
            grant(eve)

            val outcomes =
                whileAdminRoleHeld(
                    { asAdmin(ada) { outcomeOf { adminPeopleService.setPlatformAdmin(idOf(eve), admin = false, confirm = null) } } },
                    { asAdmin(eve) { outcomeOf { adminPeopleService.setPlatformAdmin(idOf(ada), admin = false, confirm = null) } } },
                )

            assertThat(outcomes).containsExactlyInAnyOrder("done", "LAST_ADMIN")
            assertThat(listOf(ada, eve).count { isAdmin(it) }).isEqualTo(1)
        }
    }

    /**
     * A race: Bea and Hal are platform admins who manage Acme, and the only enabled ones. Bea disables Hal
     * on People while Hal disables Bea on Members: both take the ADMIN role's row first, then Acme's, so they take turns —
     * no deadlock — and the second is refused. One enabled platform admin is left.
     */
    @Test
    fun `an admin disabling another on People while that one disables them on Members leaves one enabled admin`() {
        val hal = "admin-actions-hal@acme.example"
        TenancyMembers(members, projectMembers, roles).join(user(hal, Roles.ADMIN), fixture.acme.id!!, manager = true)
        withNoOtherAdmins {
            grant(bea)
            grant(hal)
            val admin = roles.findByName(Roles.ADMIN)!!.id!!
            jdbc.update("DELETE FROM user_roles WHERE role_id = ? AND user_id = ?", admin, idOf(ada))
            try {
                val outcomes =
                    whileAdminRoleHeld(
                        { asAdmin(bea) { outcomeOf { adminPeopleService.setEnabled(idOf(hal), enabled = false) } } },
                        { asManager(hal, fixture.acme.id!!) { outcomeOf { memberService.update(idOf(bea), UpdateMemberRequest(enabled = false)) } } },
                    )

                assertThat(outcomes).containsExactlyInAnyOrder("done", "LAST_ADMIN")
                assertThat(listOf(bea, hal).count { users.findByEmail(it)!!.enabled }).isEqualTo(1)
            } finally {
                jdbc.update("INSERT INTO user_roles (user_id, role_id) VALUES (?, ?) ON CONFLICT DO NOTHING", idOf(ada), admin)
            }
        }
    }

    /** An action that changes nothing says so in the platform's log, rather than claiming a change. */
    @Test
    fun `an action that changes nothing is audited as no change`() {
        assertThat(call(ada, "PUT", "/api/admin/people/${idOf(cal)}/enabled", """{"enabled":false}""").statusCode()).isEqualTo(200)
        assertThat(audit("disable-account")["details"] as String).contains("The account of $cal of Acme was already disabled")
        assertThat(call(ada, "PUT", "/api/admin/people/${idOf(eve)}/enabled", """{"enabled":true}""").statusCode()).isEqualTo(200)
        assertThat(audit("enable-account")["details"] as String).contains("The account of $eve was already enabled")
        assertThat(call(ada, "PUT", "/api/admin/people/${idOf(ada)}/platform-admin", """{"admin":true,"confirm":"$ada"}""").statusCode())
            .isEqualTo(200)
        assertThat(audit("grant-platform-admin")["details"] as String).contains("$ada is already a platform admin")
        assertThat(call(ada, "PUT", "/api/admin/people/${idOf(eve)}/platform-admin", """{"admin":false}""").statusCode()).isEqualTo(200)
        assertThat(audit("revoke-platform-admin")["details"] as String).contains("$eve is not a platform admin")
    }

    @Test
    fun `deleting a member's account lets go of what it held in its organization, audited with the organization as target`() {
        val open = task(fixture.globexWeb, "GLX-31", DeliveryPhase.IMPLEMENT, dan)
        val agent =
            TenantContext.run(fixture.globexWeb) {
                agents.save(DeliveryAgent(name = "admin-actions-dan", ownerEmail = dan, phases = "IMPLEMENT")).id!!
            }
        val invitation =
            invitations.save(
                OrgInvitation(
                    orgId = fixture.globex.id!!,
                    email = dan,
                    tokenHash = "7".repeat(64),
                    expiresAt = Instant.now().plus(Duration.ofDays(1)),
                ),
            )

        val dansId = idOf(dan)
        val dansMembership = members.findAllByUserIdOrderByCreatedAtAscIdAsc(dansId).singleOrNull()!!.id!!
        assertThat(jdbc.queryForObject("SELECT count(*) FROM project_members WHERE member_id = ?", Long::class.java, dansMembership)).isOne()
        assertThat(call(ada, "DELETE", "/api/admin/people/${idOf(dan)}?confirm=nope").json().path("code").asText()).isEqualTo("CONFIRMATION_MISMATCH")
        val deleted = call(ada, "DELETE", "/api/admin/people/${idOf(dan)}?confirm=$dan")

        assertThat(deleted.statusCode()).describedAs(deleted.body()).isEqualTo(200)
        assertThat(deleted.json().path("deleted").asBoolean()).isTrue()
        assertThat(deleted.json().path("organizationClosed").asBoolean()).isFalse()
        assertThat(
            deleted.json().path("consequences").asText(),
        ).isEqualTo("owner cleared on 1 open task(s); 1 agent(s) disabled; their open invitation revoked")
        assertThat(users.findByEmail(dan)).isNull()
        assertThat(jdbc.queryForObject("SELECT count(*) FROM org_members WHERE user_id = ?", Long::class.java, dansId)).isZero()
        assertThat(jdbc.queryForObject("SELECT count(*) FROM project_members WHERE member_id = ?", Long::class.java, dansMembership)).isZero()
        assertThat(jdbc.queryForObject("SELECT count(*) FROM user_roles WHERE user_id = ?", Long::class.java, dansId)).isZero()
        assertThat(jdbc.queryForObject("SELECT operator_email FROM delivery_tasks WHERE id = ?", String::class.java, open)).isNull()
        assertThat(
            jdbc.queryForObject("SELECT status FROM delivery_agents WHERE id = ?", String::class.java, agent),
        ).isEqualTo(AgentStatus.DISABLED.name)
        assertThat(invitations.findById(invitation.id!!).get().status).isEqualTo(InvitationStatus.REVOKED)
        val row =
            jdbc.queryForMap(
                "SELECT org_id, module, target_entity, target_id, details FROM audit_logs WHERE username = ? AND action = 'delete-account' AND outcome = 'SUCCESS'",
                ada,
            )
        assertThat(row["org_id"]).isNull()
        assertThat(row["module"]).isEqualTo("platform")
        assertThat(row["target_entity"] to row["target_id"]).isEqualTo("organization" to fixture.globex.id.toString())
        assertThat(row["details"] as String).contains("Deleted the account of $dan of Globex")
        assertThat(organizations.findById(fixture.globex.id!!).get().status).isEqualTo(OrganizationStatus.ACTIVE)
    }

    @Test
    fun `deleting an organization's only member closes it, and an account in none is deleted as it is`() {
        fun soleMemberOf(email: String) =
            call(ada, "GET", "/api/admin/people?q=$email")
                .json()
                .path("items")
                .single()
                .path("soleMemberOf")
        assertThat(soleMemberOf(solo).asText()).describedAs("the dialog's warning").isEqualTo("Initech")
        assertThat(soleMemberOf(dan).isNull).describedAs("Globex has others").isTrue()
        assertThat(soleMemberOf(eve).isNull).describedAs("in no organization").isTrue()

        val closed = call(ada, "DELETE", "/api/admin/people/${idOf(solo)}?confirm=$solo")

        assertThat(closed.statusCode()).describedAs(closed.body()).isEqualTo(200)
        assertThat(closed.json().path("organizationClosed").asBoolean()).isTrue()
        val closedOrganization = organizations.findById(initech.id!!).get()
        assertThat(closedOrganization.status).isEqualTo(OrganizationStatus.ARCHIVED)
        assertThat(closedOrganization.statusReason).isEqualTo("Closed: its last member's account was deleted")
        assertThat(projects.findById(initechWeb.id!!).get().archivedAt).isNotNull()

        val loner = call(ada, "DELETE", "/api/admin/people/${idOf(eve)}?confirm=$eve")
        assertThat(loner.statusCode()).isEqualTo(200)
        assertThat(loner.json().path("consequences").asText()).isEqualTo("they were in no organization")
        assertThat(users.findByEmail(eve)).isNull()
    }

    /** Hooli does not close with its last member (`closes_with_last_member` off): the dialog warns of nothing, and it stays open. */
    @Test
    fun `deleting the only member of an organization that does not close with its last member leaves it open`() {
        val hooli =
            organizations.save(
                Organization(slug = "hooli-admin-actions", name = "Hooli", status = OrganizationStatus.ACTIVE, closesWithLastMember = false),
            )
        try {
            val hooliWeb = projects.save(Project(orgId = hooli.id!!, key = "web", name = "Web", storageKey = "hooli-admin-actions-web"))
            TenancyMembers(members, projectMembers, roles).join(user(keeper), hooli.id!!, manager = true)
            val listed = call(ada, "GET", "/api/admin/people?q=$keeper").json().path("items").single()
            assertThat(listed.path("soleMemberOf").isNull).describedAs("nothing closes with this account").isTrue()

            val deleted = call(ada, "DELETE", "/api/admin/people/${idOf(keeper)}?confirm=$keeper")

            assertThat(deleted.statusCode()).describedAs(deleted.body()).isEqualTo(200)
            assertThat(deleted.json().path("organizationClosed").asBoolean()).isFalse()
            assertThat(users.findByEmail(keeper)).isNull()
            assertThat(organizations.findById(hooli.id!!).get().status).isEqualTo(OrganizationStatus.ACTIVE)
            assertThat(projects.findById(hooliWeb.id!!).get().archivedAt).isNull()
        } finally {
            organizations.deleteById(hooli.id!!)
        }
    }

    @Test
    fun `an organization's only enabled manager while others remain, and one's own account, are not deleted`() {
        val manager = call(ada, "DELETE", "/api/admin/people/${idOf(gil)}?confirm=$gil")
        assertThat(manager.statusCode()).isEqualTo(409)
        assertThat(manager.json().path("code").asText()).isEqualTo("LAST_MANAGER")
        val own = call(ada, "DELETE", "/api/admin/people/${idOf(ada)}?confirm=$ada")
        assertThat(own.statusCode()).isEqualTo(409)
        assertThat(own.json().path("code").asText()).isEqualTo("SELF")
        assertThat(call(ada, "DELETE", "/api/admin/people/${UUID.randomUUID()}?confirm=x").statusCode()).isEqualTo(404)
        assertThat(users.findByEmail(gil)).isNotNull()
        assertThat(users.findByEmail(ada)).isNotNull()
    }

    /** Runs [block] with no enabled platform admin but Ada — every other one's role put back after it. */
    private fun withNoOtherAdmins(block: () -> Unit) {
        val admin = roles.findByName(Roles.ADMIN)!!.id!!
        val others = jdbc.queryForList("SELECT user_id FROM user_roles WHERE role_id = ? AND user_id <> ?", UUID::class.java, admin, idOf(ada))
        others.forEach { jdbc.update("DELETE FROM user_roles WHERE role_id = ? AND user_id = ?", admin, it) }
        try {
            block()
        } finally {
            others.forEach { jdbc.update("INSERT INTO user_roles (user_id, role_id) VALUES (?, ?) ON CONFLICT DO NOTHING", it, admin) }
        }
    }

    /**
     * Runs [actors] at once while a transaction of the test's own holds the ADMIN role's row, and lets go of it only once every
     * one of them is seen waiting for that row in Postgres: they overlap on every run, whatever the scheduler does. What each
     * answered, in order. A path that took no such lock would never be seen waiting, and the test would fail on it.
     */
    private fun whileAdminRoleHeld(vararg actors: () -> String): List<String> {
        val pool = Executors.newFixedThreadPool(actors.size + 1)
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            val holder =
                pool.submit {
                    dataSource.connection.use { connection ->
                        connection.autoCommit = false
                        connection.prepareStatement("SELECT id FROM roles WHERE name = 'ADMIN' FOR NO KEY UPDATE").executeQuery().close()
                        locked.countDown()
                        release.await(30, TimeUnit.SECONDS)
                        connection.rollback()
                    }
                }
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue()
            val outcomes = actors.map { actor -> pool.submit<String> { actor() } }
            await().atMost(Duration.ofSeconds(20)).until { waitingForTheAdminRole() >= actors.size }
            release.countDown()
            holder.get(30, TimeUnit.SECONDS)
            return outcomes.map { it.get(30, TimeUnit.SECONDS) }
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    /** How many sessions wait now for a lock on the ADMIN role's row, as [com.synder.cruise.security.repository.RoleRepository.lockByName] takes it. */
    private fun waitingForTheAdminRole(): Int =
        jdbc.queryForObject(
            "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock' " +
                "AND query LIKE '%FROM roles WHERE name = %FOR NO KEY UPDATE%'",
            Int::class.java,
        )!!

    /** "done", or the code of the platform admin panel's refusal. */
    private fun outcomeOf(action: () -> Any?): String =
        try {
            action()
            "done"
        } catch (e: AdminRefusal) {
            e.code
        }

    /** [block] as [email], a platform admin who manages organization [orgId], on a request of its Members page. */
    private fun <T> asManager(
        email: String,
        orgId: UUID,
        block: () -> T,
    ): T {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(
                email,
                null,
                listOf(Roles.USER, Roles.MANAGER, Roles.ADMIN).map { SimpleGrantedAuthority("ROLE_$it") },
            )
        try {
            return TenantContext.run(Tenant(orgId, projectId = null), block)
        } finally {
            SecurityContextHolder.clearContext()
        }
    }

    private fun grant(email: String) {
        val response = call(ada, "PUT", "/api/admin/people/${idOf(email)}/platform-admin", """{"admin":true,"confirm":"$email"}""")
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(200)
    }

    private fun isAdmin(email: String) = users.findByEmail(email)!!.roles.any { it.name == Roles.ADMIN }

    /** [block] as [email], a platform admin, on a request of the admin panel: as nobody. */
    private fun <T> asAdmin(
        email: String,
        block: () -> T,
    ): T {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(email, null, listOf(SimpleGrantedAuthority("ROLE_ADMIN"), SimpleGrantedAuthority("ROLE_USER")))
        try {
            return TenantContext.runAsNobody(block)
        } finally {
            SecurityContextHolder.clearContext()
        }
    }

    private fun task(
        tenant: Tenant,
        issueKey: String,
        phase: DeliveryPhase,
        operator: String,
    ): UUID =
        TenantContext.run(tenant) {
            tasks
                .save(
                    DeliveryTask(issueKey = issueKey).apply {
                        this.phase = phase
                        operatorEmail = operator
                    },
                ).id!!
        }

    private fun audit(action: String): Map<String, Any?> =
        jdbc.queryForMap(
            "SELECT org_id, module, details FROM audit_logs WHERE username = ? AND action = ? AND outcome = 'SUCCESS' ORDER BY timestamp DESC LIMIT 1",
            ada,
            action,
        )

    private fun targetOf(
        action: String,
        outcome: String,
    ): String? =
        jdbc.queryForObject(
            "SELECT target_id FROM audit_logs WHERE username = ? AND action = ? AND outcome = ? ORDER BY timestamp DESC LIMIT 1",
            String::class.java,
            ada,
            action,
            outcome,
        )

    private fun idOf(email: String) = users.findByEmail(email)!!.id!!

    private fun user(
        email: String,
        vararg onAccount: String,
        enabled: Boolean = true,
        google: Boolean = true,
    ): User {
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        return users.save(
            User(
                email = email,
                firstName = "Act",
                lastName = "Ion",
                enabled = enabled,
                authProvider = if (google) AuthProvider.GOOGLE else AuthProvider.LOCAL,
                roles = held,
            ),
        )
    }

    /** A request as [who] — an email, signed in now, or a bearer token itself. */
    private fun call(
        who: String,
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> {
        val token = if (who.contains('@')) tokens.accessTokenOf(who, users) else who
        return http.send(
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer $token")
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())
}
