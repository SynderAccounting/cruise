package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.domain.InvitationStatus
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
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
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * A project's People and Invitations pages over HTTP. Acme has web and api; it has no QA unless a test turns it on. Bea
 * manages Acme; Pia is PROJECT_MANAGER of web; Leo is LEAD of web and develops in api; Dana develops in web; Otto is in Acme
 * with api alone.
 *
 * The application context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class ProjectPeopleIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var invitations: OrgInvitationRepository

    @Autowired lateinit var dataSource: DataSource

    private val bea = "people-bea@acme.example"
    private val pia = "people-pia@acme.example"
    private val leo = "people-leo@acme.example"
    private val dana = "people-dana@acme.example"
    private val otto = "people-otto@acme.example"
    private val newcomer = "people-newcomer@acme.example"
    private val people = listOf(bea, pia, leo, dana, otto, newcomer)

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val web get() = fixture.acmeWeb.projectId!!
    private val api get() = fixture.acmeApi.projectId!!
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "project-people")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(bea, "Bea", "Boss"), fixture.acme.id!!, manager = true)
        join.join(user(pia, "Pia", "Lead"), fixture.acme.id!!, projects = mapOf(web to setOf(Roles.PROJECT_MANAGER)))
        join.join(user(leo, "Leo", "Lane"), fixture.acme.id!!, projects = mapOf(web to setOf(Roles.LEAD), api to setOf(Roles.DEVELOPER)))
        join.join(user(dana, "Dana", "Lee"), fixture.acme.id!!, projects = mapOf(web to setOf(Roles.DEVELOPER)))
        join.join(user(otto, "Otto", "Other"), fixture.acme.id!!, projects = mapOf(api to setOf(Roles.DEVELOPER)))
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", fixture.acme.id, fixture.globex.id)
        jdbc.update("DELETE FROM audit_logs WHERE username IN (${people.joinToString { "?" }})", *people.toTypedArray())
        people.forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    /** Every enabled member of the organization, by name, with their access to the request's project. */
    @Test
    fun `the people page lists the organization's members with their access to this project`() {
        // A token is one project's: Otto's for web shows on web's page, Dana's for api does not.
        val token = "INSERT INTO user_project_tokens (user_id, project_id, github_token) VALUES (?, ?, 'v2:not-read-here')"
        jdbc.update(token, idOf(otto), web)
        jdbc.update(token, idOf(dana), api)
        val disabled = user("people-gone@acme.example", "Gone", "Away")
        TenancyMembers(members, projectMembers, roles).join(disabled, fixture.acme.id!!)
        jdbc.update("UPDATE users SET enabled = false WHERE id = ?", disabled.id)

        val page = call(pia, "GET", "/api/project/people", project = "web")

        assertThat(page.statusCode()).describedAs(page.body()).isEqualTo(200)
        val body = page.json()
        assertThat(body.path("project").path("key").asText()).isEqualTo("web")
        assertThat(body.path("project").path("id").asText()).isEqualTo(web.toString())
        assertThat(body.path("project").path("qa").asBoolean()).isFalse()
        val rows = body.path("people").associateBy { it.path("email").asText() }
        assertThat(body.path("people").map { it.path("name").asText() })
            .containsExactly("Bea Boss", "Dana Lee", "Leo Lane", "Otto Other", "Pia Lead")
        assertThat(rows.getValue(bea).let { it.path("orgManager").asBoolean() to it.path("access").asBoolean() }).isEqualTo(true to true)
        assertThat(rows.getValue(dana).path("roles").map { it.asText() }).containsExactly(Roles.DEVELOPER)
        assertThat(rows.getValue(otto).let { it.path("access").asBoolean() to it.path("roles").size() }).isEqualTo(false to 0)
        assertThat(rows.getValue(otto).path("hasGithubToken").asBoolean()).isTrue()
        assertThat(rows.getValue(dana).path("hasGithubToken").asBoolean()).describedAs("a token for api only").isFalse()
        assertThat(rows.getValue(pia).path("userId").asText()).isEqualTo(idOf(pia).toString())
        jdbc.update("DELETE FROM audit_logs WHERE username = ?", disabled.email)
        users.delete(disabled)
    }

    /** A project manager grants any project role in their project, project manager included, and takes it away. */
    @Test
    fun `a project manager grants and takes away access and roles in their project, and only there`() {
        val granted = patch(pia, otto, """{"access":true,"roles":["PROJECT_MANAGER","LEAD"]}""")

        assertThat(granted.statusCode()).describedAs(granted.body()).isEqualTo(200)
        assertThat(granted.json().path("roles").map { it.asText() }).containsExactly(Roles.LEAD, Roles.PROJECT_MANAGER)
        assertThat(rolesIn(otto, web)).containsExactlyInAnyOrder(Roles.PROJECT_MANAGER, Roles.LEAD)
        assertThat(rolesIn(otto, api)).describedAs("another project's access untouched").containsExactly(Roles.DEVELOPER)
        assertThat(audit("update-project-access")).isEqualTo("Otto Other: Web: access as LEAD, PROJECT_MANAGER")

        val narrowed = patch(pia, otto, """{"access":true,"roles":["DEVELOPER"]}""")
        assertThat(narrowed.statusCode()).isEqualTo(200)
        assertThat(audit("update-project-access")).isEqualTo("Otto Other: Web +DEVELOPER −LEAD −PROJECT_MANAGER")

        val revoked = patch(pia, dana, """{"access":false}""")
        assertThat(revoked.statusCode()).isEqualTo(200)
        assertThat(revoked.json().path("access").asBoolean()).isFalse()
        assertThat(projectMembers.findByProjectIdAndMemberId(web, memberOf(dana))).isNull()
        assertThat(call(dana, "GET", "/api/org", project = "web").statusCode()).describedAs("web is no longer hers").isEqualTo(403)

        // A project id in the body is no field of the change: the request's project is the one changed.
        val smuggled = patch(pia, otto, """{"access":false,"projectId":"$api"}""")
        assertThat(smuggled.statusCode()).isEqualTo(200)
        assertThat(rolesIn(otto, api)).containsExactly(Roles.DEVELOPER)
        assertThat(projectMembers.findByProjectIdAndMemberId(web, memberOf(otto))).isNull()
    }

    /** Their own row, an organization manager's, a stranger, a role that is none, and QA in a project without it. */
    @Test
    fun `a project manager changes neither their own row nor an organization manager's, and roles are checked`() {
        val self = patch(pia, pia, """{"access":true,"roles":["DEVELOPER"]}""")
        val manager = patch(pia, bea, """{"access":false}""")
        val stranger = call(pia, "PATCH", "/api/project/people/${UUID.randomUUID()}", """{"access":false}""", "web")
        val unknownRole = patch(pia, otto, """{"access":true,"roles":["MANAGER"]}""")
        val qa = patch(pia, otto, """{"access":true,"roles":["QA"]}""")

        assertThat(self.statusCode()).isEqualTo(409)
        assertThat(self.json().path("code").asText()).isEqualTo("SELF")
        assertThat(manager.statusCode()).isEqualTo(409)
        assertThat(manager.json().path("code").asText()).isEqualTo("ORG_MANAGER")
        assertThat(manager.json().path("message").asText()).isEqualTo("Bea Boss manages the organization and reaches every project")
        assertThat(stranger.statusCode()).isEqualTo(404)
        assertThat(unknownRole.statusCode()).isEqualTo(400)
        assertThat(qa.statusCode()).isEqualTo(400)
        assertThat(qa.json().path("message").asText()).isEqualTo("Web has no QA: the QA role can't be given in it")
        assertThat(rolesIn(pia, web)).containsExactly(Roles.PROJECT_MANAGER)
        assertThat(projectMembers.findByProjectIdAndMemberId(web, memberOf(otto))).isNull()

        assertThat(call(dana, "GET", "/api/project/people", project = "web").statusCode()).describedAs("a developer").isEqualTo(403)
        assertThat(call(pia, "GET", "/api/project/people", project = "api").statusCode()).describedAs("not hers to manage").isEqualTo(403)
        assertThat(call(bea, "GET", "/api/project/people", project = "api").statusCode()).describedAs("the organization's manager").isEqualTo(200)
    }

    /** A Lead switches Developer and QA of anyone with access to the project — a project manager's and his own included. */
    @Test
    fun `a lead switches developer and QA of people with access, and his own`() {
        withQa()

        assertThat(call(leo, "GET", "/api/project/people", project = "web").statusCode()).isEqualTo(200)
        val developer = patch(leo, dana, """{"access":true,"roles":["QA"]}""")
        assertThat(developer.statusCode()).describedAs(developer.body()).isEqualTo(200)
        assertThat(rolesIn(dana, web)).containsExactly(Roles.QA)
        assertThat(audit("update-project-access")).isEqualTo("Dana Lee: Web +QA −DEVELOPER")

        val manager = patch(leo, pia, """{"access":true,"roles":["PROJECT_MANAGER","DEVELOPER","QA"]}""")
        assertThat(manager.statusCode()).describedAs(manager.body()).isEqualTo(200)
        assertThat(rolesIn(pia, web)).containsExactlyInAnyOrder(Roles.PROJECT_MANAGER, Roles.DEVELOPER, Roles.QA)

        val own = patch(leo, leo, """{"access":true,"roles":["LEAD","DEVELOPER","QA"]}""")
        assertThat(own.statusCode()).describedAs(own.body()).isEqualTo(200)
        assertThat(rolesIn(leo, web)).containsExactlyInAnyOrder(Roles.LEAD, Roles.DEVELOPER, Roles.QA)
        assertThat(patch(leo, leo, """{"access":true,"roles":["LEAD"]}""").statusCode()).isEqualTo(200)
        assertThat(rolesIn(leo, web)).containsExactly(Roles.LEAD)
    }

    /** Access, Lead and Project manager are a manager's to give; an organization manager's row and his own access are nobody's. */
    @Test
    fun `a lead gives or takes away neither access nor lead nor project manager`() {
        val give = patch(leo, otto, """{"access":true,"roles":["DEVELOPER"]}""")
        val take = patch(leo, dana, """{"access":false}""")
        val lead = patch(leo, dana, """{"access":true,"roles":["DEVELOPER","LEAD"]}""")
        val manager = patch(leo, dana, """{"access":true,"roles":["DEVELOPER","PROJECT_MANAGER"]}""")
        val demote = patch(leo, pia, """{"access":true,"roles":["DEVELOPER"]}""")
        val orgManager = patch(leo, bea, """{"access":true,"roles":["DEVELOPER"]}""")
        val ownLead = patch(leo, leo, """{"access":true,"roles":["DEVELOPER"]}""")
        val ownAccess = patch(leo, leo, """{"access":false}""")

        for (refused in listOf(give, take)) {
            assertThat(refused.statusCode()).describedAs(refused.body()).isEqualTo(403)
            assertThat(refused.json().path("code").asText()).isEqualTo("LEAD_ACCESS")
        }
        assertThat(give.json().path("message").asText())
            .isEqualTo("A Lead can't give or take away access to Web — a Project Manager or an organization manager can")
        for (refused in listOf(lead, manager, demote)) {
            assertThat(refused.statusCode()).describedAs(refused.body()).isEqualTo(403)
            assertThat(refused.json().path("code").asText()).isEqualTo("LEAD_ROLES")
        }
        assertThat(lead.json().path("message").asText())
            .isEqualTo(
                "A Lead switches only Developer, QA and Product Owner — " +
                    "Lead and Project Manager are given by a Project Manager or an organization manager",
            )
        assertThat(orgManager.statusCode()).isEqualTo(409)
        assertThat(orgManager.json().path("code").asText()).isEqualTo("ORG_MANAGER")
        assertThat(ownLead.statusCode()).isEqualTo(409)
        assertThat(ownLead.json().path("code").asText()).isEqualTo("SELF")
        assertThat(ownLead.json().path("message").asText())
            .isEqualTo("You can't change your own Lead or Project Manager role — another Project Manager or an organization manager can")
        assertThat(ownAccess.statusCode()).isEqualTo(409)
        assertThat(ownAccess.json().path("code").asText()).isEqualTo("SELF")

        assertThat(projectMembers.findByProjectIdAndMemberId(web, memberOf(otto))).isNull()
        assertThat(rolesIn(dana, web)).containsExactly(Roles.DEVELOPER)
        assertThat(rolesIn(pia, web)).containsExactly(Roles.PROJECT_MANAGER)
        assertThat(rolesIn(leo, web)).containsExactly(Roles.LEAD)
        val invited = call(leo, "POST", "/api/project/invitations", """{"email":"$newcomer","roles":[]}""", "web")
        assertThat(invited.statusCode()).describedAs("invitations stay a manager's").isEqualTo(403)
    }

    /** The request's project is the one acted on, and a Lead of web holds nothing of the kind in api or in another organization. */
    @Test
    fun `a lead of one project is refused on another`() {
        val list = call(leo, "GET", "/api/project/people", project = "api")
        val change = call(leo, "PATCH", "/api/project/people/${idOf(otto)}", """{"access":true,"roles":["QA"]}""", "api")
        val elsewhere = call(leo, "GET", "/api/project/people", project = fixture.globexWeb.projectId.toString())
        val smuggled = patch(leo, otto, """{"access":true,"roles":["DEVELOPER"],"projectId":"$api"}""")

        assertThat(list.statusCode()).describedAs(list.body()).isEqualTo(403)
        assertThat(change.statusCode()).describedAs(change.body()).isEqualTo(403)
        assertThat(elsewhere.statusCode()).describedAs(elsewhere.body()).isIn(403, 404)
        assertThat(smuggled.statusCode()).describedAs("web's page: otto has no access to web").isEqualTo(403)
        assertThat(rolesIn(otto, api)).containsExactly(Roles.DEVELOPER)
    }

    /** A project manager switches his own Developer and QA as a Lead does; his own access and roles stay another's to change. */
    @Test
    fun `a project manager switches his own developer and QA, never his own access or roles`() {
        withQa()

        val own = patch(pia, pia, """{"access":true,"roles":["PROJECT_MANAGER","DEVELOPER","QA"]}""")
        assertThat(own.statusCode()).describedAs(own.body()).isEqualTo(200)
        assertThat(rolesIn(pia, web)).containsExactlyInAnyOrder(Roles.PROJECT_MANAGER, Roles.DEVELOPER, Roles.QA)

        val refused =
            listOf(
                """{"access":true,"roles":["PROJECT_MANAGER","LEAD","DEVELOPER","QA"]}""",
                """{"access":true,"roles":["DEVELOPER","QA"]}""",
                """{"access":false}""",
            ).map { patch(pia, pia, it) }
        refused.forEach {
            assertThat(it.statusCode()).describedAs(it.body()).isEqualTo(409)
            assertThat(it.json().path("code").asText()).isEqualTo("SELF")
        }
        assertThat(rolesIn(pia, web)).containsExactlyInAnyOrder(Roles.PROJECT_MANAGER, Roles.DEVELOPER, Roles.QA)
    }

    /** Neither a Lead nor a manager: the page is not theirs, to read or to change. */
    @Test
    fun `a member who is neither lead nor project manager is refused the page`() {
        val list = call(dana, "GET", "/api/project/people", project = "web")
        val change = patch(dana, dana, """{"access":true,"roles":["DEVELOPER","QA"]}""")

        assertThat(list.statusCode()).isEqualTo(403)
        assertThat(change.statusCode()).isEqualTo(403)
        assertThat(rolesIn(dana, web)).containsExactly(Roles.DEVELOPER)
    }

    /** An invitation into the organization with this project alone, as a MEMBER, and its accept gives that project only. */
    @Test
    fun `a project manager invites into the organization with this project alone, and the accept gives that project only`() {
        val created = call(pia, "POST", "/api/project/invitations", """{"email":"$newcomer","roles":["DEVELOPER"]}""", "web")

        assertThat(created.statusCode()).describedAs(created.body()).isEqualTo(201)
        val invitation = created.json().path("invitation")
        assertThat(invitation.path("orgRole").asText()).isEqualTo("MEMBER")
        assertThat(invitation.path("projects").map { it.path("key").asText() to it.path("roles").map { r -> r.asText() } })
            .containsExactly("web" to listOf(Roles.DEVELOPER))
        assertThat(created.json().path("link").asText()).contains("#token=")

        users.save(user(newcomer, "New", "Comer").apply { emailVerifiedAt = Instant.now() })
        val accepted = call(newcomer, "POST", "/api/invitations/accept", """{"invitationId":"${invitation.path("id").asText()}"}""")
        assertThat(accepted.statusCode()).describedAs(accepted.body()).isEqualTo(200)
        val held = members.findByOrgIdAndUserId(fixture.acme.id!!, idOf(newcomer))!!
        assertThat(held.isManager).isFalse()
        assertThat(projectMembers.findByMemberId(held.id!!).map { it.projectId }).containsExactly(web)
    }

    /** Resend, a new link and a revoke act on this page's own kind of invitation only; anything else is not found. */
    @Test
    fun `a project manager resends, renews and revokes only invitations of their project alone`() {
        val own = idOf(call(pia, "POST", "/api/project/invitations", """{"email":"people-own@acme.example","roles":[]}""", "web"))
        val apiOnly = idOf(invite(bea, "people-api@acme.example", """[{"projectId":"$api","roles":["DEVELOPER"]}]"""))
        val both = idOf(invite(bea, "people-both@acme.example", """[{"projectId":"$web","roles":[]},{"projectId":"$api","roles":[]}]"""))
        val manager = idOf(invite(bea, "people-manager@acme.example", """[{"projectId":"$web","roles":[]}]""", orgRole = "MANAGER"))

        val listed = call(pia, "GET", "/api/project/invitations", project = "web").json()
        assertThat(listed.path("invitations").associate { it.path("id").asText() to it.path("editable").asBoolean() })
            .containsExactlyInAnyOrderEntriesOf(mapOf(own.toString() to true, both.toString() to false, manager.toString() to false))
        assertThat(listed.path("invitations").first().has("email")).describedAs("the tab's fields at the top").isTrue()
        assertThat(listed.path("openCount").asLong()).isEqualTo(3)

        assertThat(call(pia, "POST", "/api/project/invitations/$own/resend", project = "web").statusCode()).isEqualTo(200)
        assertThat(call(pia, "POST", "/api/project/invitations/$own/link", project = "web").statusCode()).isEqualTo(200)
        for (other in listOf(apiOnly, both, manager)) {
            assertThat(call(pia, "POST", "/api/project/invitations/$other/resend", project = "web").statusCode()).describedAs("$other").isEqualTo(404)
            assertThat(call(pia, "POST", "/api/project/invitations/$other/link", project = "web").statusCode()).isEqualTo(404)
            assertThat(call(pia, "DELETE", "/api/project/invitations/$other", project = "web").statusCode()).isEqualTo(404)
            assertThat(invitations.findById(other).orElseThrow().status).isEqualTo(InvitationStatus.PENDING)
        }
        assertThat(call(pia, "DELETE", "/api/project/invitations/$own", project = "web").statusCode()).isEqualTo(204)
        assertThat(invitations.findById(own).orElseThrow().status).isEqualTo(InvitationStatus.REVOKED)
        assertThat(call(pia, "GET", "/api/org/invitations", project = "web").statusCode()).describedAs("the organization's tab").isEqualTo(403)
        jdbc.update("DELETE FROM org_invitations WHERE org_id = ?", fixture.acme.id)
    }

    /** Acme gets the QA flow; web has it unless switched off for the project. */
    private fun withQa() = jdbc.update("UPDATE organizations SET qa_enabled = true WHERE id = ?", fixture.acme.id)

    private fun patch(
        caller: String,
        target: String,
        body: String,
    ) = call(caller, "PATCH", "/api/project/people/${idOf(target)}", body, "web")

    /** [manager]'s invitation of [email] on the organization's tab. */
    private fun invite(
        manager: String,
        email: String,
        projects: String,
        orgRole: String = "MEMBER",
    ) = call(manager, "POST", "/api/org/invitations", """{"email":"$email","orgRole":"$orgRole","projects":$projects}""")

    /** The invitation a create answered. */
    private fun idOf(response: HttpResponse<String>): UUID {
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(201)
        return UUID.fromString(
            response
                .json()
                .path("invitation")
                .path("id")
                .asText(),
        )
    }

    private fun idOf(email: String): UUID = users.findByEmail(email)!!.id!!

    private fun memberOf(email: String): UUID = members.findByOrgIdAndUserId(fixture.acme.id!!, idOf(email))!!.id!!

    private fun rolesIn(
        email: String,
        projectId: UUID,
    ): List<String> = projectMembers.findWithRoles(memberOf(email), listOf(projectId)).flatMap { row -> row.roles.map { it.name } }

    /** The summary of Acme's newest audit row of [action]. */
    private fun audit(action: String): String? =
        jdbc
            .queryForList(
                "SELECT details FROM audit_logs WHERE org_id = ? AND action = ? ORDER BY timestamp DESC LIMIT 1",
                String::class.java,
                fixture.acme.id,
                action,
            ).singleOrNull()
            ?.let { json.readTree(it).path("summary").asText() }

    private fun user(
        email: String,
        first: String,
        last: String,
    ): User =
        users.findByEmail(email)
            ?: users.save(
                User(
                    email = email,
                    firstName = first,
                    lastName = last,
                    authProvider = AuthProvider.GOOGLE,
                    roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER))),
                ),
            )

    /** A call of [email]'s, in [project] (its key) when one is named. */
    private fun call(
        email: String,
        method: String,
        path: String,
        body: String? = null,
        project: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(email, users)}")
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        project?.let { request.header("X-Cruise-Project", it) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())
}
