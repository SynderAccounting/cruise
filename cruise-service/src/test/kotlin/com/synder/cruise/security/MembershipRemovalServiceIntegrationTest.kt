package com.synder.cruise.security

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.AgentStatus
import com.synder.cruise.delivery.domain.DeliveryAgent
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.repository.DeliveryAgentRepository
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.delivery.service.OrganizationSessionStops
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.Tenancy
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.data.domain.PageRequest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * Remove from organization and Leave organization over HTTP: every organization, the seed organization
 * included, has both. Acme (web, api): Bea manages it, Dana develops in web and tests in api,
 * Ada is a platform admin who manages nothing. Globex (web): Otto manages it.
 *
 * The context is OrgMembersIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class MembershipRemovalServiceIntegrationTest {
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

    @Autowired lateinit var audit: AuditLogRepository

    @Autowired lateinit var tenancy: Tenancy

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var transactionManager: PlatformTransactionManager

    @Autowired lateinit var settings: DeliverySettingsResolver

    @TempDir lateinit var repos: File

    private val bea = "removal-bea@acme.example"
    private val dana = "removal-dana@acme.example"
    private val ada = "removal-ada@acme.example"
    private val pat = "removal-pat@acme.example"
    private val otto = "removal-otto@globex.example"
    private val cleo = "removal-cleo@seed.example"
    private val cora = "removal-cora@seed.example"
    private val sam = "removal-sam@acme.example"
    private val ivy = "removal-ivy@acme.example"
    private val solo = "removal-solo@acme.example"

    private lateinit var fixture: TenancyFixture
    private lateinit var join: TenancyMembers
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    private val acme get() = fixture.acme.id!!
    private val web get() = fixture.acmeWeb.projectId!!
    private val api get() = fixture.acmeApi.projectId!!

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "removal")
        join = TenancyMembers(members, projectMembers, roles)
        join.join(user(bea, "Bea"), acme, manager = true)
        join.join(user(dana, "Dana"), acme, projects = mapOf(web to setOf(Roles.DEVELOPER), api to setOf(Roles.QA)))
        join.join(user(ada, "Ada", Roles.ADMIN), acme)
        join.join(user(otto, "Otto"), fixture.globex.id!!, manager = true, projects = mapOf(fixture.globexWeb.projectId!! to emptySet()))
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", acme, fixture.globex.id)
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?, ?, ?, ?, ?, ?, ?)", cleo, cora, dana, sam, ivy, solo, pat, ada)
        users.findByEmail(solo)?.id?.let { soloId ->
            for (org in jdbc.queryForList("SELECT id FROM organizations WHERE created_by = ? OR slug = ?", UUID::class.java, soloId, SOLO_SLUG)) {
                jdbc.update("DELETE FROM audit_logs WHERE org_id = ?", org)
                jdbc.update("DELETE FROM organizations WHERE id = ?", org)
            }
        }
        jdbc.update("DELETE FROM organizations WHERE slug = ?", SOLO_SLUG)
        listOf(bea, dana, ada, pat, otto, cleo, cora, sam, ivy, solo).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `a manager removes a member - membership, access and roles go, the account and everything else stay`() {
        val danaId = idOf(dana)
        val access =
            jdbc.queryForList(
                "SELECT pm.id FROM project_members pm JOIN org_members m ON m.id = pm.member_id WHERE m.user_id = ?",
                UUID::class.java,
                danaId,
            )
        assertThat(access).hasSize(2)
        val open = task(fixture.acmeWeb, "RMV-1", DeliveryPhase.IMPLEMENT, operator = dana.uppercase())
        val done = task(fixture.acmeWeb, "RMV-2", DeliveryPhase.DONE, operator = dana)
        val archived = task(fixture.acmeApi, "RMV-3", DeliveryPhase.REVIEW, operator = dana)
        val elsewhere = task(fixture.globexWeb, "GLX-1", DeliveryPhase.PLAN, operator = dana)
        val someoneElses = task(fixture.acmeWeb, "RMV-4", DeliveryPhase.PLAN, operator = bea)
        val agent = agent(fixture.acmeWeb, "removal-dana-web", dana)
        val otherOrgAgent = agent(fixture.globexWeb, "removal-dana-globex", dana)
        projects.save(projects.findById(api).get().apply { archivedAt = Instant.now() })
        users.updateLastProjectId(dana, web)

        val response = call(bea, "DELETE", "/api/org/members/$danaId")

        assertThat(response.statusCode()).isEqualTo(204)
        assertThat(response.body()).isEmpty()
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(danaId).singleOrNull()).isNull()
        assertThat(jdbc.queryForObject("SELECT count(*) FROM project_members WHERE id IN (?, ?)", Long::class.java, *access.toTypedArray())).isZero()
        assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM project_member_roles WHERE project_member_id IN (?, ?)",
                Long::class.java,
                *access.toTypedArray(),
            ),
        ).isZero()
        assertThat(operatorOf(open)).describedAs("an open task they owned waits for its next owner").isNull()
        assertThat(operatorOf(archived)).describedAs("an archived project's open task too").isNull()
        assertThat(operatorOf(done)).describedAs("a DONE task keeps the name as history").isEqualTo(dana)
        assertThat(operatorOf(elsewhere)).describedAs("another organization's task").isEqualTo(dana)
        assertThat(operatorOf(someoneElses)).isEqualTo(bea)
        assertThat(statusOf(agent)).isEqualTo(AgentStatus.DISABLED)
        assertThat(statusOf(otherOrgAgent)).describedAs("another organization's agent").isEqualTo(AgentStatus.ACTIVE)
        assertThat(users.findLastProjectIdByEmail(dana)).isNull()
        val account = users.findByEmail(dana)
        assertThat(account).describedAs("the account stays").isNotNull()
        assertThat(account!!.enabled).isTrue()

        val next = call(dana, "GET", "/api/org")
        assertThat(next.statusCode()).isEqualTo(403)
        assertThat(next.json().path("code").asText()).isEqualTo("NOT_A_MEMBER")
        assertThat(call(dana, "GET", "/api/auth/me").statusCode()).describedAs("still signed in, as nobody").isEqualTo(200)
        assertThat(call(bea, "GET", "/api/org/members").json().path("members").map { it.path("email").asText() }).doesNotContain(dana)
        assertThat(auditDetails(bea, "remove-member")).contains(
            "Removed $dana from the organization; owner cleared on 2 open task(s); 1 agent(s) disabled",
        )
    }

    @Test
    fun `every guard refuses with its code and writes nothing`() {
        val adaId = idOf(ada)

        assertThat(refusal(call(bea, "DELETE", "/api/org/members/${UUID.randomUUID()}"))).isEqualTo(404 to "NOT_FOUND")
        assertThat(refusal(call(bea, "DELETE", "/api/org/members/${idOf(otto)}"))).describedAs("another organization's").isEqualTo(404 to "NOT_FOUND")
        assertThat(refusal(call(bea, "DELETE", "/api/org/members/${idOf(bea)}"))).isEqualTo(409 to "SELF")
        assertThat(refusal(call(bea, "DELETE", "/api/org/members/$adaId"))).isEqualTo(403 to "PLATFORM_ADMIN")
        assertThat(refusal(call(bea, "DELETE", "/api/org/membership"))).describedAs("the only enabled manager").isEqualTo(409 to "LAST_MANAGER")
        assertThat(call(dana, "DELETE", "/api/org/members/${idOf(bea)}").statusCode()).describedAs("not a manager").isEqualTo(403)
        assertThat(call(otto, "DELETE", "/api/org/members/${idOf(dana)}").statusCode()).describedAs("Globex's manager").isEqualTo(404)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(adaId).singleOrNull()).isNotNull()
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(bea)).singleOrNull()).isNotNull()
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(dana)).singleOrNull()).isNotNull()
    }

    @Test
    fun `the list says whom the caller may remove - never themselves, a platform admin only to another`() {
        join.join(user(pat, "Pat", Roles.ADMIN), acme, manager = true)

        val byBea =
            call(bea, "GET", "/api/org/members").json().path("members").associate {
                it.path("email").asText() to
                    it.path("canRemove").asBoolean()
            }
        val byPat =
            call(pat, "GET", "/api/org/members").json().path("members").associate {
                it.path("email").asText() to
                    it.path("canRemove").asBoolean()
            }

        assertThat(byBea)
            .containsEntry(dana, true)
            .containsEntry(bea, false)
            .containsEntry(ada, false)
            .containsEntry(pat, false)
        assertThat(byPat).containsEntry(ada, true).containsEntry(bea, true).containsEntry(pat, false)

        assertThat(call(pat, "DELETE", "/api/org/members/${idOf(ada)}").statusCode()).describedAs("a platform admin removes one").isEqualTo(204)
        assertThat(call(pat, "DELETE", "/api/org/members/${idOf(bea)}").statusCode()).describedAs("another manager is left").isEqualTo(204)
        assertThat(refusal(call(pat, "DELETE", "/api/org/membership"))).describedAs("now the only one").isEqualTo(409 to "LAST_MANAGER")
    }

    @Test
    fun `a member leaves, lands in no organization, and can accept another organization's invitation`() {
        // An address invitations may go to on this portal (the allowed domains); a Google account, as a company address's is.
        join.join(user(sam, "Sam"), acme, projects = mapOf(web to setOf(Roles.DEVELOPER)))
        val open = task(fixture.acmeWeb, "RMV-5", DeliveryPhase.RESEARCH, operator = sam)
        jdbc.update("UPDATE users SET email_verified_at = now() WHERE email = ?", sam)

        val left = call(sam, "DELETE", "/api/org/membership")

        assertThat(left.statusCode()).isEqualTo(204)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(sam)).singleOrNull()).isNull()
        assertThat(operatorOf(open)).isNull()
        assertThat(call(sam, "GET", "/api/org").json().path("code").asText()).isEqualTo("NOT_A_MEMBER")
        assertThat(
            auditDetails(sam, "leave-organization"),
        ).contains("$sam left the organization; owner cleared on 1 open task(s); 0 agent(s) disabled")

        val invitation =
            call(
                otto,
                "POST",
                "/api/org/invitations",
                """{"email":"$sam","orgRole":"MEMBER","projects":[{"projectId":"${fixture.globexWeb.projectId}","roles":["DEVELOPER"]}]}""",
            )
        assertThat(invitation.statusCode()).describedAs(invitation.body()).isEqualTo(201)
        val token =
            invitation
                .json()
                .path("link")
                .asText()
                .substringAfter("#token=")
        val accepted = call(sam, "POST", "/api/invitations/accept", """{"token":"$token"}""")
        assertThat(accepted.statusCode()).describedAs(accepted.body()).isEqualTo(200)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(sam)).singleOrNull()?.orgId).isEqualTo(fixture.globex.id)
    }

    /**
     * An invitation sent before the person joined some other way (another invitation, say) stays PENDING while they are a
     * member; once they are taken out it is revoked, so coming back takes a new one. Another organization's is theirs to keep.
     */
    @Test
    fun `removal revokes the organization's open invitation to the person, and only that one`() {
        val ivyAccount = user(ivy, "Ivy")
        jdbc.update("UPDATE users SET email_verified_at = now() WHERE email = ?", ivy)
        val toAcme = invite(bea, ivy, fixture.acmeWeb)
        val toGlobex = invite(otto, ivy, fixture.globexWeb)
        join.join(ivyAccount, acme, projects = mapOf(web to setOf(Roles.DEVELOPER)))

        assertThat(call(bea, "DELETE", "/api/org/members/${ivyAccount.id}").statusCode()).isEqualTo(204)

        assertThat(invitationStatus(acme, ivy)).isEqualTo("REVOKED")
        assertThat(invitationStatus(fixture.globex.id!!, ivy)).describedAs("another organization's").isEqualTo("PENDING")
        assertThat(
            jdbc.queryForObject("SELECT status_changed_by FROM org_invitations WHERE org_id = ? AND email = ?", UUID::class.java, acme, ivy),
        ).describedAs("revoked by the manager who removed them").isEqualTo(idOf(bea))
        assertThat(auditDetails(bea, "remove-member")).contains("0 agent(s) disabled; their open invitation revoked")
        val again = call(ivy, "POST", "/api/invitations/accept", """{"token":"$toAcme"}""")
        assertThat(refusal(again)).describedAs("the old link no longer lets them back in").isEqualTo(410 to "INVITATION_CLOSED")
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(ivyAccount.id!!).singleOrNull()).isNull()
        assertThat(toGlobex).isNotBlank()
    }

    @Test
    fun `leaving revokes the organization's open invitation to the leaver`() {
        val ivyAccount = user(ivy, "Ivy")
        jdbc.update("UPDATE users SET email_verified_at = now() WHERE email = ?", ivy)
        invite(bea, ivy, fixture.acmeWeb)
        join.join(ivyAccount, acme, projects = mapOf(web to setOf(Roles.DEVELOPER)))

        assertThat(call(ivy, "DELETE", "/api/org/membership").statusCode()).isEqualTo(204)

        assertThat(invitationStatus(acme, ivy)).isEqualTo("REVOKED")
        assertThat(
            jdbc.queryForObject("SELECT status_changed_by FROM org_invitations WHERE org_id = ? AND email = ?", UUID::class.java, acme, ivy),
        ).isEqualTo(ivyAccount.id)
    }

    /**
     * The only member of an organization may leave it although they are its last manager: it closes with them — ARCHIVED,
     * its live projects archived — and stays closed: its jobs skip it, the platform admin finds it under ARCHIVED and can't
     * resume it, an invitation to it is refused, and its former member is a person in no organization who may start another.
     */
    @Test
    fun `the only member leaves - the organization closes, and everything treats it as closed`() {
        val (soloOrg, soloWeb) = soloOrganization()
        val soloId = idOf(solo)
        val oldArchive =
            jdbc.queryForObject(
                "SELECT archived_at FROM projects WHERE org_id = ? AND key = 'old'",
                Timestamp::class.java,
                soloOrg,
            )
        val ivyAccount = user(ivy, "Ivy")
        jdbc.update("UPDATE users SET email_verified_at = now() WHERE email = ?", ivy)
        val toSolo = invite(solo, ivy, soloWeb)
        val stops = ListAppender<ILoggingEvent>().apply { start() }
        val stopsLog = LoggerFactory.getLogger(OrganizationSessionStops::class.java) as Logger
        stopsLog.addAppender(stops)

        val left =
            try {
                call(solo, "DELETE", "/api/org/membership").also {
                    await().atMost(Duration.ofSeconds(10)).untilAsserted {
                        assertThat(stops.list.map { it.formattedMessage })
                            .describedAs("what it ran here is stopped once the closing commits")
                            .contains("Organization $soloOrg is closed: stopped 0 session(s)")
                    }
                }
            } finally {
                stopsLog.detachAppender(stops)
            }

        assertThat(left.statusCode()).describedAs(left.body()).isEqualTo(204)
        val row = jdbc.queryForMap("SELECT status, status_reason, status_changed_at, status_changed_by FROM organizations WHERE id = ?", soloOrg)
        assertThat(row["status"]).isEqualTo("ARCHIVED")
        assertThat(row["status_reason"]).isEqualTo("Closed by its last member")
        assertThat(row["status_changed_by"]).isEqualTo(soloId)
        assertThat(row["status_changed_at"]).isNotNull()
        assertThat(jdbc.queryForMap("SELECT archived_at, archived_by FROM projects WHERE id = ?", soloWeb.projectId))
            .containsEntry("archived_by", soloId)
            .extractingByKey("archived_at")
            .isEqualTo(row["status_changed_at"])
        assertThat(jdbc.queryForObject("SELECT archived_at FROM projects WHERE org_id = ? AND key = 'old'", Timestamp::class.java, soloOrg))
            .describedAs("a project archived before keeps when it was")
            .isEqualTo(oldArchive)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(soloId).singleOrNull()).isNull()
        assertThat(auditDetails(solo, "leave-organization", soloOrg))
            .contains("$solo left the organization; owner cleared on 0 open task(s); 0 agent(s) disabled; ")
            .contains("they were its last member, so it is closed and its 1 project(s) archived")

        assertThat(tenancy.liveProjects().map { it.orgId }).describedAs("the jobs' projects").doesNotContain(soloOrg)
        val archivedTab = call(ada, "GET", "/api/admin/organizations?status=ARCHIVED").json()
        assertThat(archivedTab.map { it.path("id").asText() to it.path("statusReason").asText() })
            .contains(soloOrg.toString() to "Closed by its last member")
        assertThat(
            call(ada, "GET", "/api/admin/organizations?status=ACTIVE").json().map { it.path("id").asText() },
        ).doesNotContain(soloOrg.toString())
        assertThat(call(ada, "POST", "/api/admin/organizations/$soloOrg/resume").statusCode()).describedAs("closed for good").isEqualTo(409)

        val accepted = call(ivy, "POST", "/api/invitations/accept", """{"token":"$toSolo"}""")
        assertThat(refusal(accepted)).isEqualTo(409 to "ORG_NOT_ACTIVE")
        assertThat(accepted.json().path("message").asText()).isEqualTo("Solo can't take new members right now.")
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(ivyAccount.id!!).singleOrNull()).isNull()

        val me = call(solo, "GET", "/api/auth/me").json()
        assertThat(me.path("organization").isMissingNode || me.path("organization").isNull).isTrue()
        withSignUpOpen {
            assertThat(call(solo, "GET", "/api/auth/me").json().path("onboarding").asText()).isEqualTo("CREATE_ORGANIZATION")
            val made =
                call(solo, "POST", "/api/organizations", """{"name":"Solo Again","website":"","project":{"name":"Web","key":"web"}}""")
            assertThat(made.statusCode()).describedAs(made.body()).isEqualTo(201)
            assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(soloId).singleOrNull()?.orgId).isNotEqualTo(soloOrg).isNotNull()
        }
    }

    /**
     * An accept and the closing leave take the organization's row lock in turn: an accept that comes while the organization
     * is being closed waits, and then finds it closed — nobody becomes a member of a closed organization.
     */
    @Test
    fun `an accept waits for an organization's closing and is refused, never a member of a closed one`() {
        val (soloOrg, soloWeb) = soloOrganization()
        val ivyAccount = user(ivy, "Ivy")
        jdbc.update("UPDATE users SET email_verified_at = now() WHERE email = ?", ivy)
        val token = invite(solo, ivy, soloWeb)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val accept =
                TransactionTemplate(transactionManager).execute {
                    // The closing's lock, held: as the leave holds it from its first statement to its commit.
                    val closing = organizations.findByIdForUpdate(soloOrg)!!
                    closing.status = OrganizationStatus.ARCHIVED
                    organizations.saveAndFlush(closing)
                    val pending = executor.submit<HttpResponse<String>> { call(ivy, "POST", "/api/invitations/accept", """{"token":"$token"}""") }
                    Thread.sleep(1_000)
                    assertThat(pending.isDone).describedAs("the accept waits for the closing to commit").isFalse()
                    pending
                }!!
            assertThat(refusal(accept.get(20, TimeUnit.SECONDS))).isEqualTo(409 to "ORG_NOT_ACTIVE")
            assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(ivyAccount.id!!).singleOrNull()).isNull()
        } finally {
            executor.shutdownNow()
        }
    }

    /** A platform admin deleting an account lets go of what it held in the organization, as a removal does. */
    @Test
    fun `deleting an account clears its open tasks' owner and disables its agents there`() {
        join.join(user(pat, "Pat", Roles.ADMIN), acme, manager = true)
        val open = task(fixture.acmeWeb, "RMV-6", DeliveryPhase.IMPLEMENT, operator = dana)
        val done = task(fixture.acmeWeb, "RMV-7", DeliveryPhase.DONE, operator = dana)
        val elsewhere = task(fixture.globexWeb, "GLX-2", DeliveryPhase.PLAN, operator = dana)
        val agent = agent(fixture.acmeWeb, "removal-dana-deleted", dana)

        assertThat(call(pat, "DELETE", "/api/admin/people/${idOf(dana)}?confirm=$dana").statusCode()).isEqualTo(200)

        assertThat(users.findByEmail(dana)).isNull()
        assertThat(operatorOf(open)).describedAs("no ghost owner on an open task").isNull()
        assertThat(operatorOf(done)).isEqualTo(dana)
        assertThat(operatorOf(elsewhere)).describedAs("another organization's task").isEqualTo(dana)
        assertThat(statusOf(agent)).isEqualTo(AgentStatus.DISABLED)
        // The platform's own log: no organization, the organization as the target.
        assertThat(
            jdbc.queryForObject(
                "SELECT details FROM audit_logs WHERE username = ? AND action = 'delete-account' AND org_id IS NULL AND target_id = ?",
                String::class.java,
                pat,
                acme.toString(),
            ),
        ).contains("Deleted the account of $dana of Acme; owner cleared on 1 open task(s); 1 agent(s) disabled")
    }

    /** The seed organization is an organization like any other: its people leave, its managers remove. */
    @Test
    fun `the seed organization's people may leave it too`() {
        join.join(user(cleo, "Cleo"), SeedTenancy.ORG_ID)

        assertThat(call(cleo, "GET", "/api/org").json().path("capabilities").has("removeFromOrganization")).isFalse()
        assertThat(call(cleo, "DELETE", "/api/org/membership").statusCode()).isEqualTo(204)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(cleo)).singleOrNull()).isNull()
    }

    @Test
    fun `a manager of the seed organization removes a member, as any organization's manager does`() {
        join.join(user(cora, "Cora"), SeedTenancy.ORG_ID, manager = true)
        join.join(user(cleo, "Cleo"), SeedTenancy.ORG_ID)

        val listed = call(cora, "GET", "/api/org/members").json().path("members").single { it.path("email").asText() == cleo }
        assertThat(listed.path("canRemove").asBoolean()).isTrue()
        assertThat(call(cora, "DELETE", "/api/org/members/${idOf(cleo)}").statusCode()).isEqualTo(204)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(cleo)).singleOrNull()).isNull()
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(cora)).singleOrNull()?.orgId).isEqualTo(SeedTenancy.ORG_ID)
    }

    /** Solo: one live project (web), one archived long ago (old), and its only member — Solo, its manager. */
    private fun soloOrganization(): Pair<UUID, Tenant> {
        val organization = organizations.save(Organization(slug = SOLO_SLUG, name = "Solo", status = OrganizationStatus.ACTIVE))
        val web = projects.save(Project(orgId = organization.id!!, key = "web", name = "Web", storageKey = "$SOLO_SLUG-web"))
        projects.save(
            Project(
                orgId = organization.id!!,
                key = "old",
                name = "Old",
                storageKey = "$SOLO_SLUG-old",
                archivedAt = Instant.parse("2026-01-02T03:04:05Z"),
            ),
        )
        val account = user(solo, "Solo")
        jdbc.update("UPDATE users SET email_verified_at = now() WHERE email = ?", solo)
        join.join(account, organization.id!!, manager = true)
        return organization.id!! to Tenant(organization.id!!, web.id, web.storageKey)
    }

    /** [block] with sign-up OPEN and new projects' directories under [repos], as before afterwards. */
    private fun withSignUpOpen(block: () -> Unit) {
        val mode = platformValue(PlatformSettingKeys.SIGNUP_MODE)
        val reposPath = platformValue(DeliverySettingKeys.REPOS_BASE_PATH)
        setPlatform(PlatformSettingKeys.SIGNUP_MODE, "OPEN")
        setPlatform(DeliverySettingKeys.REPOS_BASE_PATH, repos.absolutePath)
        try {
            block()
        } finally {
            setPlatform(PlatformSettingKeys.SIGNUP_MODE, mode)
            setPlatform(DeliverySettingKeys.REPOS_BASE_PATH, reposPath)
        }
    }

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

    private fun agent(
        tenant: Tenant,
        name: String,
        owner: String,
    ): UUID = TenantContext.run(tenant) { agents.save(DeliveryAgent(name = name, ownerEmail = owner, phases = "IMPLEMENT")).id!! }

    /** [manager]'s invitation of [email] to [project] as a developer; answers the link's token. */
    private fun invite(
        manager: String,
        email: String,
        project: Tenant,
    ): String {
        val sent =
            call(
                manager,
                "POST",
                "/api/org/invitations",
                """{"email":"$email","orgRole":"MEMBER","projects":[{"projectId":"${project.projectId}","roles":["DEVELOPER"]}]}""",
            )
        assertThat(sent.statusCode()).describedAs(sent.body()).isEqualTo(201)
        return sent
            .json()
            .path("link")
            .asText()
            .substringAfter("#token=")
    }

    private fun invitationStatus(
        orgId: UUID,
        email: String,
    ): String? = jdbc.queryForObject("SELECT status FROM org_invitations WHERE org_id = ? AND email = ?", String::class.java, orgId, email)

    private fun operatorOf(task: UUID): String? =
        jdbc.queryForObject("SELECT operator_email FROM delivery_tasks WHERE id = ?", String::class.java, task)

    private fun statusOf(agent: UUID): AgentStatus =
        AgentStatus.valueOf(jdbc.queryForObject("SELECT status FROM delivery_agents WHERE id = ?", String::class.java, agent)!!)

    private fun user(
        email: String,
        first: String,
        vararg onAccount: String,
    ): User {
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        return users.save(User(email = email, firstName = first, lastName = "Test", authProvider = AuthProvider.GOOGLE, roles = held))
    }

    private fun idOf(email: String) = users.findByEmail(email)!!.id!!

    private fun refusal(response: HttpResponse<String>): Pair<Int, String> = response.statusCode() to response.json().path("code").asText()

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
                .header("X-Forwarded-For", CLIENT)
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body().ifEmpty { "{}" })

    private companion object {
        const val SOLO_SLUG = "removal-solo"

        /** This class's client address, forwarded as a proxy's would be: the wizard's limiter counts creates per client. */
        const val CLIENT = "203.0.113.48"
    }

    /** The newest audit row of [who]'s [action] in [orgId] (Acme unless said), as stored. */
    private fun auditDetails(
        who: String,
        action: String,
        orgId: UUID = acme,
    ): String? =
        audit
            .findFiltered(who, "members", action, orgId, PageRequest.of(0, 1))
            .content
            .single()
            .details
}
