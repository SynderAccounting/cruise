package com.synder.cruise.security

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.email.CapturingEmailSender
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.security.service.EmailTokens
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.domain.InvitationStatus
import com.synder.cruise.tenancy.repository.OrgInvitationRepository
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
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken
import org.springframework.security.oauth2.core.oidc.OidcIdToken
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser

/**
 * Invitations over HTTP, run by [InvitationIntegrationTest]. Acme's manager Bea invites addresses into
 * Acme; messages reach [CapturingEmailSender], never a server. Every test's people and organizations carry a tag of their
 * own: the limits count per organization and address across the whole context, and every context shares one database.
 */
abstract class InvitationScenarios {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var invitations: OrgInvitationRepository

    @Autowired lateinit var capture: CapturingEmailSender

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var google: OAuth2AuthenticationSuccessHandler

    protected val tag = UUID.randomUUID().toString().take(8)
    protected lateinit var fixture: TenancyFixture
    protected lateinit var join: TenancyMembers
    protected val jdbc by lazy { JdbcTemplate(dataSource) }
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    protected val boss get() = "inv-boss-$tag@acme.example"
    protected val dev get() = "inv-dev-$tag@acme.example"
    protected val admin get() = "inv-admin-$tag@acme.example"
    protected val globexBoss get() = "inv-gboss-$tag@acme.example"
    protected val stranger get() = "inv-stranger-$tag@acme.example"
    protected val jordan get() = "inv-jordan-$tag@acme.example"
    protected val sam get() = "inv-sam-$tag@acme.example"

    /** Every address a test used: their accounts are deleted and their captured messages forgotten after it. */
    private val addresses = mutableSetOf<String>()

    /** The platform rows a test changed, with their values before. */
    private val changed = mutableMapOf<String, String?>()

    protected val web get() = fixture.acmeWeb.projectId!!
    protected val api get() = fixture.acmeApi.projectId!!
    protected val acme get() = fixture.acme.id!!

    @BeforeEach
    fun setUpInvitations() {
        fixture = TenancyFixture(organizations, projects, "inv-$tag")
        join = TenancyMembers(members, projectMembers, roles)
        join.join(user(boss, "Bea", "Boss"), acme, manager = true)
        join.join(user(dev, "Dana", "Lee"), acme, projects = mapOf(web to setOf(Roles.DEVELOPER)))
        join.join(user(admin, "Ada", "Admin", Roles.ADMIN), acme)
        join.join(user(globexBoss, "Gus", "Globex"), fixture.globex.id!!, manager = true)
        user(stranger, "Stan", "Ger")
        setPlatform(PlatformSettingKeys.EMAIL_ENABLED, "true")
        setPlatform(PlatformSettingKeys.EMAIL_SMTP_HOST, "smtp.example.com")
        // This context lets in acme.example addresses alone, the tests' company domain, whose invitations Google alone
        // accepts: no company domain here, unless a test says otherwise.
        setPlatform(PlatformSettingKeys.COMPANY_DOMAINS, "[]")
    }

    @AfterEach
    fun tearDownInvitations() {
        changed.forEach { (key, value) -> writePlatform(key, value) }
        changed.clear()
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", acme, fixture.globex.id)
        (addresses + listOf(jordan, sam)).forEach { address ->
            jdbc.update("DELETE FROM audit_logs WHERE username = ?", address)
            users.findAllByEmailInAnyCase(address).forEach(users::delete)
            capture.forget(address)
        }
        fixture.close()
    }

    @Test
    fun `a manager invites an address - one row keeping its token's hash, and one email with the fragment link`() {
        val response = invite(boss, jordan, projects = """[{"projectId":"$web","roles":["DEVELOPER"]}]""")

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(201)
        val body = response.json()
        val link = body.path("link").asText()
        val token = link.substringAfter("/invite#token=")
        assertThat(link).startsWith("http").contains("/invite#token=")
        assertThat(body.path("emailSent").asBoolean()).isTrue()
        val item = body.path("invitation")
        assertThat(item.path("email").asText()).isEqualTo(jordan)
        assertThat(item.path("orgRole").asText()).isEqualTo("MEMBER")
        assertThat(item.path("status").asText()).isEqualTo("PENDING")
        assertThat(item.path("projects").map { it.path("key").asText() to it.path("roles").map(JsonNode::asText) })
            .containsExactly("web" to listOf("DEVELOPER"))
        assertThat(item.path("invitedBy").path("name").asText()).isEqualTo("Bea Boss")
        assertThat(item.path("sendCount").asInt()).isEqualTo(1)

        val row = invitations.findById(UUID.fromString(item.path("id").asText())).get()
        assertThat(row.tokenHash).isNotEqualTo(token).isEqualTo(EmailTokens.hashOf(token))
        assertThat(row.invitedBy).isEqualTo(idOf(boss))
        val sent = capture.awaitSentTo(jordan)
        assertThat(sent).hasSize(1)
        assertThat(sent.single().message.link).isEqualTo(link)
        assertThat(sent.single().message.subject).isEqualTo("Bea Boss invited you to Acme on Cruise")
        assertThat(sent.single().message.text).contains("as a Member, with access to: Web (Developer).")
        assertThat(auditSummary("create-invitation")).isEqualTo("Invited $jordan as Member: Web +DEVELOPER")
    }

    @Test
    fun `with delivery off the invitation is made and its link answered, and nothing is sent`() {
        setPlatform(PlatformSettingKeys.EMAIL_ENABLED, "false")

        val response = invite(boss, jordan, orgRole = "MANAGER", projects = "[]")

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(201)
        assertThat(response.json().path("emailSent").asBoolean()).isFalse()
        assertThat(response.json().path("link").asText()).contains("/invite#token=")
        assertThat(
            response
                .json()
                .path("invitation")
                .path("orgRole")
                .asText(),
        ).isEqualTo("MANAGER")
        assertThat(
            response
                .json()
                .path("invitation")
                .path("sendCount")
                .asInt(),
        ).isZero()
        assertThat(
            response
                .json()
                .path("invitation")
                .path("sentAt")
                .isNull,
        ).isTrue()
        assertThat(capture.sentTo(jordan)).isEmpty()
    }

    @Test
    fun `the tab lists open, expired and declined invitations, one per address and newest first, and counts the open ones`() {
        val open = idOf(invite(boss, jordan))
        val expired = idOf(invite(boss, sam))
        jdbc.update("UPDATE org_invitations SET expires_at = now() - interval '1 day' WHERE id = ?", expired)
        val declined = idOf(invite(boss, "inv-declined-$tag@acme.example"))
        jdbc.update("UPDATE org_invitations SET status = 'DECLINED', status_changed_at = now() WHERE id = ?", declined)
        val revoked = idOf(invite(boss, "inv-revoked-$tag@acme.example"))
        call(boss, "DELETE", "/api/org/invitations/$revoked")
        addresses += listOf("inv-declined-$tag@acme.example", "inv-revoked-$tag@acme.example")

        val listed = call(boss, "GET", "/api/org/invitations").json()

        assertThat(listed.path("invitations").map { it.path("id").asText() to it.path("status").asText() })
            .containsExactly(declined.toString() to "DECLINED", expired.toString() to "EXPIRED", open.toString() to "PENDING")
        assertThat(listed.path("openCount").asLong()).isEqualTo(1)
    }

    @Test
    fun `a refused invitation writes nothing, its grants or its address named`() {
        val other = fixture.globexWeb.projectId!!
        jdbc.update("UPDATE projects SET archived_at = now() WHERE id = ?", api)
        val refusals =
            listOf(
                """[{"projectId":"$other","roles":["DEVELOPER"]}]""" to "is not a live project of this organization",
                """[{"projectId":"$api","roles":["DEVELOPER"]}]""" to "is not a live project of this organization",
                """[{"projectId":"$web","roles":[]},{"projectId":"$web","roles":["LEAD"]}]""" to "is listed more than once",
                """[{"projectId":"$web","roles":["QA"]}]""" to "has no QA",
                """[{"projectId":"$web","roles":["MANAGER"]}]""" to "is not a project role",
                "[]" to "Give them at least one project, or make them a manager",
            )

        for ((grants, sentence) in refusals) {
            val refused = invite(boss, jordan, projects = grants)

            assertThat(refused.statusCode()).describedAs(grants).isEqualTo(400)
            assertThat(refused.json().path("message").asText()).describedAs(grants).contains(sentence)
        }
        val badAddress = invite(boss, "not-an-address")
        assertThat(badAddress.statusCode()).isEqualTo(400)
        assertThat(
            badAddress
                .json()
                .path("errors")
                .path("email")
                .asText(),
        ).isEqualTo("Enter a valid email address")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM org_invitations WHERE org_id = ?", Int::class.java, acme)).isZero()
    }

    @Test
    fun `a member here is refused by name, an open invitation is named with its id, and an expired one is replaced`() {
        val member = invite(boss, dev.uppercase())
        assertThat(member.statusCode()).isEqualTo(409)
        assertThat(member.json().path("code").asText()).isEqualTo("ALREADY_A_MEMBER")
        assertThat(member.json().path("message").asText()).isEqualTo("$dev is already a member of Acme")

        val first = idOf(invite(boss, jordan))
        val again = invite(boss, jordan.uppercase())
        assertThat(again.statusCode()).isEqualTo(409)
        assertThat(again.json().path("code").asText()).isEqualTo("INVITATION_EXISTS")
        assertThat(again.json().path("invitationId").asText()).isEqualTo(first.toString())
        assertThat(again.json().path("message").asText()).isEqualTo("$jordan already has an open invitation")

        jdbc.update("UPDATE org_invitations SET expires_at = now() - interval '1 minute' WHERE id = ?", first)
        val replaced = invite(boss, jordan)
        assertThat(replaced.statusCode()).describedAs(replaced.body()).isEqualTo(201)
        assertThat(invitations.findById(first).get().status).isEqualTo(InvitationStatus.EXPIRED)
    }

    /** Nothing in the answer tells whether the address has an account, or belongs to another organization. */
    @Test
    fun `the answer is the same for an unknown address, an account elsewhere and a member elsewhere`() {
        val elsewhere = "inv-elsewhere-$tag@acme.example"
        val memberElsewhere = "inv-member-elsewhere-$tag@acme.example"
        addresses += listOf(elsewhere, memberElsewhere)
        user(elsewhere, "Eli", "Where")
        join.join(user(memberElsewhere, "Mel", "Where"), fixture.globex.id!!, projects = mapOf(fixture.globexWeb.projectId!! to setOf(Roles.QA)))

        val answers =
            listOf(jordan, elsewhere, memberElsewhere).map { address ->
                val response = invite(boss, address)
                assertThat(response.statusCode()).describedAs(address).isEqualTo(201)
                response.statusCode() to comparable(response.json(), address)
            }

        assertThat(answers.distinct()).hasSize(1)
    }

    @Test
    fun `resend mails a new link and kills the old one, a new link mails nothing, and both give 7 more days`() {
        val created = invite(boss, jordan).json()
        val id = created.path("invitation").path("id").asText()
        val firstHash = invitations.findById(UUID.fromString(id)).get().tokenHash
        capture.awaitSentTo(jordan)
        jdbc.update("UPDATE org_invitations SET expires_at = now() - interval '1 hour' WHERE id = ?", UUID.fromString(id))

        val resent = call(boss, "POST", "/api/org/invitations/$id/resend")

        assertThat(resent.statusCode()).describedAs(resent.body()).isEqualTo(200)
        assertThat(resent.json().path("emailSent").asBoolean()).isTrue()
        assertThat(
            resent
                .json()
                .path("invitation")
                .path("status")
                .asText(),
        ).isEqualTo("PENDING")
        assertThat(
            capture.awaitSentTo(jordan, 2).map { it.message.link },
        ).containsExactly(created.path("link").asText(), resent.json().path("link").asText())
        val row = invitations.findById(UUID.fromString(id)).get()
        assertThat(row.tokenHash).isNotEqualTo(firstHash).isEqualTo(
            EmailTokens.hashOf(
                resent
                    .json()
                    .path("link")
                    .asText()
                    .substringAfter("#token="),
            ),
        )
        assertThat(row.expiresAt).isAfter(Instant.now().plusSeconds(6 * 24 * 3600))
        assertThat(row.sendCount).isEqualTo(2)
        assertThat(invitations.findByTokenHash(firstHash)).isNull()

        val renewed = call(boss, "POST", "/api/org/invitations/$id/link")

        assertThat(renewed.statusCode()).isEqualTo(200)
        assertThat(renewed.json().path("emailSent").asBoolean()).isFalse()
        assertThat(renewed.json().path("link").asText()).isNotEqualTo(resent.json().path("link").asText())
        assertThat(capture.sentTo(jordan)).hasSize(2)
        assertThat(auditSummary("new-invitation-link")).isEqualTo("Made a new link for the invitation of $jordan")
    }

    /**
     * An address with several rows shows its open one: here an older row, stored EXPIRED, that a new link opened again once
     * the newer invitation was declined — never while the newer one was open (INVITATION_EXISTS names it).
     */
    @Test
    fun `the tab lists one row per address - its open one, even an older row a new link opened again`() {
        val older = idOf(invite(boss, jordan))
        jdbc.update(
            "UPDATE org_invitations SET status = 'EXPIRED', status_changed_at = now(), expires_at = now() - interval '1 day' WHERE id = ?",
            older,
        )
        val newer = idOf(invite(boss, jordan))

        val refused = call(boss, "POST", "/api/org/invitations/$older/resend")

        assertThat(refused.statusCode()).isEqualTo(409)
        assertThat(refused.json().path("code").asText()).isEqualTo("INVITATION_EXISTS")
        assertThat(refused.json().path("invitationId").asText()).isEqualTo(newer.toString())
        assertThat(invitations.findById(older).get().status).isEqualTo(InvitationStatus.EXPIRED)
        assertThat(listedRows()).containsExactly(newer.toString() to "PENDING")

        jdbc.update("UPDATE org_invitations SET status = 'DECLINED', status_changed_at = now() WHERE id = ?", newer)
        assertThat(listedRows()).containsExactly(newer.toString() to "DECLINED")
        val reopened = call(boss, "POST", "/api/org/invitations/$older/link")

        assertThat(reopened.statusCode()).describedAs(reopened.body()).isEqualTo(200)
        assertThat(invitations.findById(older).get().status).isEqualTo(InvitationStatus.PENDING)
        val listed = call(boss, "GET", "/api/org/invitations").json()
        assertThat(listed.path("invitations").map { it.path("id").asText() to it.path("status").asText() })
            .containsExactly(older.toString() to "PENDING")
        assertThat(listed.path("openCount").asLong()).isEqualTo(1)
    }

    @Test
    fun `resend and a new link are refused what a new invitation is - past the open cap, with invitations stopped, or a member here`() {
        setPlatform(PlatformSettingKeys.INVITATIONS_MAX_OPEN_PER_ORG, "1")
        val lapsed = idOf(invite(boss, jordan))
        jdbc.update("UPDATE org_invitations SET expires_at = now() - interval '1 hour' WHERE id = ?", lapsed)
        val open = idOf(invite(boss, sam))

        for (action in listOf("resend", "link")) {
            val capped = call(boss, "POST", "/api/org/invitations/$lapsed/$action")
            assertThat(capped.statusCode()).describedAs(action).isEqualTo(409)
            assertThat(capped.json().path("code").asText()).isEqualTo("TOO_MANY_OPEN")
            assertThat(capped.json().path("message").asText()).isEqualTo("Acme has 1 open invitation — revoke some first")
        }
        assertThat(call(boss, "POST", "/api/org/invitations/$open/link").statusCode()).describedAs("an open one at the cap").isEqualTo(200)
        assertThat(invitations.countOpen(acme, Instant.now())).isEqualTo(1)

        setPlatform(PlatformSettingKeys.INVITATIONS_MAX_OPEN_PER_ORG, "0")
        val stopped = call(boss, "POST", "/api/org/invitations/$open/resend")
        assertThat(stopped.statusCode()).isEqualTo(409)
        assertThat(stopped.json().path("message").asText()).isEqualTo("Invitations are stopped on this Cruise right now")

        setPlatform(PlatformSettingKeys.INVITATIONS_MAX_OPEN_PER_ORG, "100")
        join.join(user(jordan, "Jordan", "Ellis"), acme)
        val member = call(boss, "POST", "/api/org/invitations/$lapsed/resend")
        assertThat(member.statusCode()).isEqualTo(409)
        assertThat(member.json().path("code").asText()).isEqualTo("ALREADY_A_MEMBER")
        assertThat(capture.awaitSentTo(jordan)).describedAs("only the first invitation was mailed").hasSize(1)
    }

    /** An address's daily number counts its mailbox, however the address is spelled, across organizations. */
    @Test
    fun `one mailbox gets its daily number of invitations from all organizations, plus tags or not`() {
        setPlatform(PlatformSettingKeys.INVITATIONS_SENDS_PER_DAY_PER_ADDRESS, "1")
        val globexGrant = """[{"projectId":"${fixture.globexWeb.projectId}","roles":[]}]"""
        assertThat(invite(boss, "inv-box-$tag+acme@acme.example").statusCode()).isEqualTo(201)

        val limited = invite(globexBoss, "Inv-Box-$tag+globex@acme.example", projects = globexGrant)

        assertThat(limited.statusCode()).describedAs(limited.body()).isEqualTo(429)
        assertThat(limited.headers().firstValue("Retry-After")).isPresent()
        assertThat(invite(globexBoss, "inv-other-box-$tag@acme.example", projects = globexGrant).statusCode()).isEqualTo(201)
    }

    /** The tab's rows, as (id, status). */
    private fun listedRows(): List<Pair<String, String>> =
        call(boss, "GET", "/api/org/invitations").json().path("invitations").map { it.path("id").asText() to it.path("status").asText() }

    @Test
    fun `revoke ends an open invitation, refuses an ended one, and another organization's id is not found`() {
        val id = idOf(invite(boss, jordan))
        val hash = invitations.findById(id).get().tokenHash

        assertThat(call(globexBoss, "DELETE", "/api/org/invitations/$id").statusCode()).isEqualTo(404)
        assertThat(call(globexBoss, "POST", "/api/org/invitations/$id/resend").statusCode()).isEqualTo(404)
        assertThat(call(globexBoss, "POST", "/api/org/invitations/$id/link").statusCode()).isEqualTo(404)
        assertThat(invitations.findById(id).get().tokenHash).describedAs("another organization's calls changed nothing").isEqualTo(hash)
        assertThat(call(boss, "DELETE", "/api/org/invitations/$id").statusCode()).isEqualTo(204)
        val again = call(boss, "DELETE", "/api/org/invitations/$id")
        assertThat(again.statusCode()).isEqualTo(409)
        assertThat(again.json().path("code").asText()).isEqualTo("INVITATION_CLOSED")
        assertThat(call(boss, "POST", "/api/org/invitations/$id/resend").statusCode()).isEqualTo(404)
        assertThat(call(boss, "POST", "/api/org/invitations/$id/link").statusCode()).isEqualTo(404)
        val row = invitations.findById(id).get()
        assertThat(row.status).isEqualTo(InvitationStatus.REVOKED)
        assertThat(row.statusChangedBy).isEqualTo(idOf(boss))
        assertThat(auditSummary("revoke-invitation")).isEqualTo("Revoked the invitation of $jordan")
    }

    @Test
    fun `the manager endpoints are a manager's - not a member's, nor a platform admin's who does not manage the organization`() {
        val id = idOf(invite(boss, jordan))

        for (caller in listOf(dev, admin)) {
            assertThat(call(caller, "GET", "/api/org/invitations").statusCode()).describedAs(caller).isEqualTo(403)
            assertThat(invite(caller, sam).statusCode()).describedAs(caller).isEqualTo(403)
            assertThat(call(caller, "POST", "/api/org/invitations/$id/resend").statusCode()).describedAs(caller).isEqualTo(403)
            assertThat(call(caller, "DELETE", "/api/org/invitations/$id").statusCode()).describedAs(caller).isEqualTo(403)
        }
        val nobody = call(stranger, "GET", "/api/org/invitations")
        assertThat(nobody.statusCode()).isEqualTo(403)
        assertThat(nobody.json().path("code").asText()).isEqualTo("NOT_A_MEMBER")
    }

    @Test
    fun `two invitations of one address at once - one is made, the other names it`() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val start = CountDownLatch(1)
            val calls =
                (1..2).map {
                    pool.submit(
                        Callable {
                            start.await()
                            invite(boss, jordan)
                        },
                    )
                }
            start.countDown()
            val answers = calls.map { it.get(30, TimeUnit.SECONDS) }

            assertThat(answers.map { it.statusCode() }).containsExactlyInAnyOrder(201, 409)
            val refused = answers.single { it.statusCode() == 409 }.json()
            assertThat(refused.path("code").asText()).isEqualTo("INVITATION_EXISTS")
            val made = answers.single { it.statusCode() == 201 }.json()
            assertThat(refused.path("invitationId").asText()).isEqualTo(made.path("invitation").path("id").asText())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `past the hourly number an organization is refused 429, the open cap 409, and 0 stops every send`() {
        setPlatform(PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_PER_ORG, "1")
        assertThat(invite(boss, jordan).statusCode()).isEqualTo(201)
        val limited = invite(boss, sam)
        assertThat(limited.statusCode()).isEqualTo(429)
        assertThat(limited.headers().firstValue("Retry-After")).isPresent()
        setPlatform(PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_PER_ORG, "50")

        setPlatform(PlatformSettingKeys.INVITATIONS_MAX_OPEN_PER_ORG, "1")
        val capped = invite(boss, sam)
        assertThat(capped.statusCode()).isEqualTo(409)
        assertThat(capped.json().path("code").asText()).isEqualTo("TOO_MANY_OPEN")
        assertThat(capped.json().path("message").asText()).isEqualTo("Acme has 1 open invitation — revoke some first")
        setPlatform(PlatformSettingKeys.INVITATIONS_MAX_OPEN_PER_ORG, "100")

        setPlatform(PlatformSettingKeys.INVITATIONS_SENDS_PER_HOUR_OVERALL, "0")
        assertThat(invite(boss, sam).statusCode()).isEqualTo(429)
        val id = idOf(call(boss, "GET", "/api/org/invitations").json().path("invitations").first())
        assertThat(call(boss, "POST", "/api/org/invitations/$id/resend").statusCode()).isEqualTo(429)
        assertThat(call(boss, "POST", "/api/org/invitations/$id/link").statusCode()).isEqualTo(429)
    }

    @Test
    fun `a person in no organization accepts by token - a member with the projects and roles, sent to the first project`() {
        val created =
            invite(boss, stranger, projects = """[{"projectId":"$api","roles":["LEAD"]},{"projectId":"$web","roles":["DEVELOPER","LEAD"]}]""")
        val token = tokenOf(created)

        val accepted = answer(stranger, "accept", """{"token":"$token"}""")

        assertThat(accepted.statusCode()).describedAs(accepted.body()).isEqualTo(200)
        val body = accepted.json()
        assertThat(body.path("organization").path("id").asText()).isEqualTo(acme.toString())
        assertThat(body.path("organization").path("name").asText()).isEqualTo("Acme")
        assertThat(body.path("redirectTo").asText()).isEqualTo("/o/${fixture.acme.slug}/p/web")
        assertThat(body.path("skippedProjects").size()).isZero()
        val member = members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(stranger)).singleOrNull()!!
        assertThat(member.orgId).isEqualTo(acme)
        assertThat(member.invitedBy).isEqualTo(idOf(boss))
        assertThat(member.isManager).isFalse()
        assertThat(rolesIn(stranger, web)).containsExactlyInAnyOrder(Roles.DEVELOPER, Roles.LEAD)
        assertThat(rolesIn(stranger, api)).containsExactly(Roles.LEAD)
        assertThat(users.findByEmail(stranger)!!.lastProjectId).isEqualTo(web)
        val row = invitations.findById(idOf(created)).get()
        assertThat(row.status).isEqualTo(InvitationStatus.ACCEPTED)
        assertThat(row.acceptedBy).isEqualTo(idOf(stranger))
        assertThat(auditRow("accept-invitation")).isEqualTo(stranger to "Accepted the invitation to Acme as Member: Web +DEVELOPER +LEAD, API +LEAD")

        val again = answer(stranger, "accept", """{"token":"$token"}""")
        assertThat(again.statusCode()).isEqualTo(200)
        assertThat(again.json()).isEqualTo(body)
        assertThat(call(stranger, "GET", "/api/org").statusCode()).describedAs("the next request runs in Acme").isEqualTo(200)
    }

    /** The next page is under the organization's address, a project or not. */
    @Test
    fun `an invitation that gives no project sends the person to the organization's address, and the first project is its last`() {
        val accepted = answer(stranger, "accept", """{"token":"${tokenOf(invite(boss, stranger, orgRole = "MANAGER", projects = "[]"))}"}""")

        assertThat(accepted.statusCode()).describedAs(accepted.body()).isEqualTo(200)
        assertThat(accepted.json().path("redirectTo").asText()).isEqualTo("/o/${fixture.acme.slug}")

        val toJordan = tokenOf(invite(boss, jordanAccount(), projects = """[{"projectId":"$api","roles":["DEVELOPER"]}]"""))
        assertThat(answer(jordan, "accept", """{"token":"$toJordan"}""").json().path("redirectTo").asText())
            .isEqualTo("/o/${fixture.acme.slug}/p/api")
        assertThat(members.findByOrgIdAndUserId(acme, idOf(jordan))!!.lastProjectId).describedAs("the membership's last project").isEqualTo(api)
    }

    @Test
    fun `the card shows to anybody, whatever token is sent, and only status, organization and inviter once the invitation ended`() {
        val created = invite(boss, jordan, orgRole = "MANAGER", projects = """[{"projectId":"$web","roles":["DEVELOPER"]}]""")
        val token = tokenOf(created)

        val cards = listOf(preview(token), preview(token, "Bearer not-a-token"), preview(token, "Bearer ${tokens.accessTokenOf(dev, users)}"))

        for (card in cards) {
            assertThat(card.statusCode()).describedAs(card.body()).isEqualTo(200)
            assertThat(card.json()).isEqualTo(cards.first().json())
        }
        val card = cards.first().json()
        assertThat(card.path("status").asText()).isEqualTo("PENDING")
        assertThat(card.path("email").asText()).isEqualTo(jordan)
        assertThat(card.path("organizationName").asText()).isEqualTo("Acme")
        assertThat(card.path("orgActive").asBoolean()).isTrue()
        assertThat(card.path("invitedBy").asText()).isEqualTo("Bea Boss")
        assertThat(card.path("orgRole").asText()).isEqualTo("MANAGER")
        assertThat(card.path("projects").map { it.path("key").asText() to it.path("roles").map(JsonNode::asText) })
            .containsExactly("web" to listOf("DEVELOPER"))
        assertThat(card.path("projects").first().has("projectId")).isFalse()
        assertThat(card.path("googleOnly").asBoolean()).isFalse()
        assertThat(card.has("expiresAt")).isTrue()
        // An invitation to a company domain's address is accepted with Google alone: listed, the card says so.
        setPlatform(PlatformSettingKeys.COMPANY_DOMAINS, """["acme.example"]""")
        assertThat(preview(token).json().path("googleOnly").asBoolean()).describedAs("acme.example listed").isTrue()
        setPlatform(PlatformSettingKeys.COMPANY_DOMAINS, "[]")

        for (unknown in listOf(EmailTokens.newToken(java.security.SecureRandom()), "not-a-token", "")) {
            val refused = preview(unknown)
            assertThat(refused.statusCode()).describedAs(unknown).isEqualTo(404)
            assertThat(refused.json().path("code").asText()).isEqualTo("INVITATION_INVALID")
        }
        jdbc.update("UPDATE organizations SET status = 'SUSPENDED' WHERE id = ?", acme)
        assertThat(preview(token).json().path("orgActive").asBoolean()).isFalse()
        jdbc.update("UPDATE organizations SET status = 'ACTIVE' WHERE id = ?", acme)
        jdbc.update("UPDATE org_invitations SET expires_at = now() - interval '1 minute' WHERE id = ?", idOf(created))
        val expired = preview(token).json()
        assertThat(expired.path("status").asText()).isEqualTo("EXPIRED")
        assertThat(expired.path("organizationName").asText()).isEqualTo("Acme")
        assertThat(expired.path("invitedBy").asText()).isEqualTo("Bea Boss")
        assertThat(expired.path("email").isNull).isTrue()
        assertThat(expired.path("projects").size()).isZero()
    }

    /** The card says nothing of whether the address has an account. */
    @Test
    fun `the card is the same whether the address has an account or not`() {
        val withAccount = invite(boss, stranger)
        val without = invite(boss, jordan)

        val one = preview(tokenOf(withAccount)).json() as ObjectNode
        val other = preview(tokenOf(without)).json() as ObjectNode

        listOf(one, other).forEach {
            it.remove("email")
            it.remove("expiresAt")
        }
        assertThat(one).isEqualTo(other)
    }

    @Test
    fun `only the confirmed account of the invitation's address accepts it, in any case`() {
        val unconfirmed = "inv-unconfirmed-$tag@acme.example"
        user(unconfirmed, "Una", "Firmed", verified = false)
        val mixedCase = "Inv-Case-$tag@Acme.example"
        user(mixedCase, "Casey", "Mixed")
        val forUnconfirmed = tokenOf(invite(boss, unconfirmed))
        val forStranger = tokenOf(invite(boss, stranger))
        val forMixed = tokenOf(invite(boss, mixedCase))

        val notConfirmed = answer(unconfirmed, "accept", """{"token":"$forUnconfirmed"}""")
        assertThat(notConfirmed.statusCode()).isEqualTo(403)
        assertThat(notConfirmed.json().path("code").asText()).isEqualTo("EMAIL_NOT_VERIFIED")
        val wrong = answer(jordanAccount(), "accept", """{"token":"$forStranger"}""")
        assertThat(wrong.statusCode()).isEqualTo(403)
        assertThat(wrong.json().path("code").asText()).isEqualTo("WRONG_ACCOUNT")
        assertThat(wrong.json().path("message").asText()).isEqualTo("This invitation is for $stranger. You're signed in as $jordan.")
        assertThat(answer(jordan, "decline", """{"token":"$forStranger"}""").json().path("code").asText()).isEqualTo("WRONG_ACCOUNT")
        assertThat(invitations.findByTokenHash(EmailTokens.hashOf(forStranger)!!)!!.status).isEqualTo(InvitationStatus.PENDING)

        assertThat(answer(mixedCase, "accept", """{"token":"$forMixed"}""").statusCode()).isEqualTo(200)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(mixedCase)).singleOrNull()!!.orgId).isEqualTo(acme)
    }

    /**
     * A member of Globex accepts Acme's invitation and belongs to both, with the
     * roles each gave — a request in an Acme project holds Acme's roles alone, one in Globex's Globex's.
     */
    @Test
    fun `a member of another organization accepts and belongs to both, holding in each only the roles it gave`() {
        val toGlobexBoss = tokenOf(invite(boss, globexBoss))

        val accepted = answer(globexBoss, "accept", """{"token":"$toGlobexBoss"}""")

        assertThat(accepted.statusCode()).describedAs(accepted.body()).isEqualTo(200)
        assertThat(accepted.json().path("redirectTo").asText()).isEqualTo("/o/${fixture.acme.slug}/p/web")
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(globexBoss)).map { it.orgId to it.isManager })
            .containsExactly(fixture.globex.id!! to true, acme to false)
        assertThat(rolesIn(globexBoss, web)).containsExactly(Roles.DEVELOPER)
        assertThat(invitations.findByTokenHash(EmailTokens.hashOf(toGlobexBoss)!!)!!.status).isEqualTo(InvitationStatus.ACCEPTED)
        val inAcme = call(globexBoss, "GET", "/api/auth/me", headers = arrayOf("X-Cruise-Project" to web.toString())).json()
        assertThat(inAcme.path("roles").map { it.asText() }).contains(Roles.DEVELOPER).doesNotContain(Roles.MANAGER)
        assertThat(inAcme.path("organizations").map { it.path("name").asText() }).containsExactly("Globex", "Acme")
        val inGlobex = call(globexBoss, "GET", "/api/auth/me", headers = arrayOf("X-Cruise-Project" to fixture.globexWeb.projectId.toString()))
        assertThat(inGlobex.json().path("roles").map { it.asText() }).contains(Roles.MANAGER).doesNotContain(Roles.DEVELOPER)
        assertThat(call(globexBoss, "GET", "/api/org/members", headers = arrayOf("X-Cruise-Org" to acme.toString())).statusCode())
            .describedAs("no manager of Acme")
            .isEqualTo(403)
    }

    @Test
    fun `a member here gets roles added and none removed`() {
        val toStranger = tokenOf(invite(boss, stranger, orgRole = "MANAGER", projects = """[{"projectId":"$api","roles":["LEAD"]}]"""))
        join.join(users.findByEmail(stranger)!!, acme, projects = mapOf(web to setOf(Roles.DEVELOPER), api to setOf(Roles.DEVELOPER)))

        val here = answer(stranger, "accept", """{"token":"$toStranger"}""")

        assertThat(here.statusCode()).describedAs(here.body()).isEqualTo(200)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(stranger)).singleOrNull()!!.isManager).isTrue()
        assertThat(rolesIn(stranger, web)).containsExactly(Roles.DEVELOPER)
        assertThat(rolesIn(stranger, api)).containsExactlyInAnyOrder(Roles.DEVELOPER, Roles.LEAD)
        assertThat(here.json().path("redirectTo").asText()).isEqualTo("/o/${fixture.acme.slug}/p/api")
    }

    @Test
    fun `expired, revoked, declined and someone else's accepted invitations are refused 410, and an expiry found is written`() {
        val expired = invite(boss, stranger)
        jdbc.update("UPDATE org_invitations SET expires_at = now() - interval '1 minute' WHERE id = ?", idOf(expired))
        val refusedExpired = answer(stranger, "accept", """{"token":"${tokenOf(expired)}"}""")
        assertThat(refusedExpired.statusCode()).isEqualTo(410)
        assertThat(refusedExpired.json().path("code").asText()).isEqualTo("INVITATION_EXPIRED")
        assertThat(invitations.findById(idOf(expired)).get().status).isEqualTo(InvitationStatus.EXPIRED)

        val revoked = invite(boss, jordan)
        call(boss, "DELETE", "/api/org/invitations/${idOf(revoked)}")
        jordanAccount()
        val refusedRevoked = answer(jordan, "accept", """{"token":"${tokenOf(revoked)}"}""")
        assertThat(refusedRevoked.statusCode()).isEqualTo(410)
        assertThat(refusedRevoked.json().path("code").asText()).isEqualTo("INVITATION_CLOSED")

        val toSam = invite(boss, sam)
        user(sam, "Sam", "Same")
        assertThat(answer(sam, "decline", """{"token":"${tokenOf(toSam)}"}""").statusCode()).isEqualTo(204)
        assertThat(answer(sam, "accept", """{"token":"${tokenOf(toSam)}"}""").json().path("code").asText()).isEqualTo("INVITATION_CLOSED")
        assertThat(answer(sam, "decline", """{"token":"${tokenOf(toSam)}"}""").statusCode()).isEqualTo(410)

        val toDev2 = invite(globexBoss, "inv-other-$tag@acme.example", projects = """[{"projectId":"${fixture.globexWeb.projectId}","roles":[]}]""")
        user("inv-other-$tag@acme.example", "Otto", "Other")
        assertThat(answer("inv-other-$tag@acme.example", "accept", """{"token":"${tokenOf(toDev2)}"}""").statusCode()).isEqualTo(200)
        val taken = answer(jordan, "accept", """{"token":"${tokenOf(toDev2)}"}""")
        assertThat(taken.statusCode()).isEqualTo(410)
        assertThat(taken.json().path("code").asText()).isEqualTo("INVITATION_CLOSED")
    }

    @Test
    fun `a resent invitation's old link is not found and its new one works, as after a new link`() {
        val created = invite(boss, stranger)
        val resent = call(boss, "POST", "/api/org/invitations/${idOf(created)}/resend")
        val renewed = call(boss, "POST", "/api/org/invitations/${idOf(created)}/link")

        for (dead in listOf(tokenOf(created), tokenOf(resent))) {
            val refused = answer(stranger, "accept", """{"token":"$dead"}""")
            assertThat(refused.statusCode()).isEqualTo(404)
            assertThat(refused.json().path("code").asText()).isEqualTo("INVITATION_INVALID")
            assertThat(preview(dead).statusCode()).isEqualTo(404)
        }
        assertThat(answer(stranger, "accept", """{"token":"${tokenOf(renewed)}"}""").statusCode()).isEqualTo(200)
    }

    /**
     * Against the manager's side: an accept waiting on the invitation's row lock decides on the row as it is once
     * it holds it. A revoke committed while it waits ends the invitation — refused, and it stays REVOKED, as the manager left it.
     */
    @Test
    fun `an accept waiting on a revoke meets the revoked invitation - refused, and the invitation stays revoked`() {
        val created = invite(boss, stranger)
        val id = idOf(created)

        val accepted =
            whileLocked(
                id,
                "UPDATE org_invitations SET status = 'REVOKED', status_changed_at = now(), status_changed_by = ? WHERE id = ?",
                idOf(boss),
                id,
            ) {
                answer(stranger, "accept", """{"token":"${tokenOf(created)}"}""")
            }

        assertThat(accepted.statusCode()).describedAs(accepted.body()).isEqualTo(410)
        assertThat(accepted.json().path("code").asText()).isEqualTo("INVITATION_CLOSED")
        val row = invitations.findById(id).get()
        assertThat(row.status).isEqualTo(InvitationStatus.REVOKED)
        assertThat(row.statusChangedBy).isEqualTo(idOf(boss))
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(stranger)).singleOrNull()).isNull()
    }

    /** As above, a new link committed while the accept waits: the link it carries is dead, and the new token stays the row's. */
    @Test
    fun `an accept waiting on a new link meets the new token - the old link is not found, and the new one stays and works`() {
        val created = invite(boss, stranger)
        val id = idOf(created)
        val renewed = EmailTokens.newToken(java.security.SecureRandom())
        val renewedHash = EmailTokens.hashOf(renewed)!!

        val accepted =
            whileLocked(id, "UPDATE org_invitations SET token_hash = ?, expires_at = now() + interval '7 days' WHERE id = ?", renewedHash, id) {
                answer(stranger, "accept", """{"token":"${tokenOf(created)}"}""")
            }

        assertThat(accepted.statusCode()).describedAs(accepted.body()).isEqualTo(404)
        assertThat(accepted.json().path("code").asText()).isEqualTo("INVITATION_INVALID")
        val row = invitations.findById(id).get()
        assertThat(row.tokenHash).isEqualTo(renewedHash)
        assertThat(row.status).isEqualTo(InvitationStatus.PENDING)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(stranger)).singleOrNull()).isNull()
        assertThat(answer(stranger, "accept", """{"token":"$renewed"}""").statusCode()).isEqualTo(200)
    }

    /**
     * The card counts per client on a limit of its own: a client past its number is refused the card (429), and a link it
     * submits to confirm an address is not — that limit is another's.
     */
    @Test
    fun `the card has a limit of its own - a client refused the card still confirms an address`() {
        val token = tokenOf(invite(boss, jordan))
        val client = nextClient()
        repeat(SignUpLimits.CARDS_PER_CLIENT) {
            assertThat(fromClient(client, "/api/invitations/preview", """{"token":"$token"}""").statusCode()).isEqualTo(200)
        }

        val limited = fromClient(client, "/api/invitations/preview", """{"token":"$token"}""")
        val verify =
            fromClient(
                client,
                "/api/auth/email/verify",
                """{"token":"${EmailTokens.newToken(java.security.SecureRandom())}","password":"correct horse battery"}""",
            )

        assertThat(limited.statusCode()).isEqualTo(429)
        assertThat(limited.headers().firstValue("Retry-After")).isPresent()
        assertThat(verify.statusCode()).describedAs(verify.body()).isNotEqualTo(429).isBetween(400, 499)
    }

    /**
     * Runs [call] on a thread of its own while another transaction holds invitation [id]'s row lock: once [call] waits on it,
     * that transaction runs [change] with [args] and commits. Answers what [call] answered.
     */
    private fun whileLocked(
        id: UUID,
        change: String,
        vararg args: Any,
        call: () -> HttpResponse<String>,
    ): HttpResponse<String> {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val locked = CountDownLatch(1)
            val waiting = CountDownLatch(1)
            val holder =
                pool.submit(
                    Callable {
                        dataSource.connection.use { connection ->
                            connection.autoCommit = false
                            connection.prepareStatement("SELECT id FROM org_invitations WHERE id = ? FOR UPDATE").use {
                                it.setObject(1, id)
                                it.executeQuery().close()
                            }
                            locked.countDown()
                            check(waiting.await(30, TimeUnit.SECONDS)) { "The call never waited on the row lock" }
                            connection.prepareStatement(change).use { statement ->
                                args.forEachIndexed { index, arg -> statement.setObject(index + 1, arg) }
                                statement.executeUpdate()
                            }
                            connection.commit()
                        }
                    },
                )
            check(locked.await(30, TimeUnit.SECONDS)) { "The row lock was never taken" }
            val answered = pool.submit(Callable { call() })
            awaitLockWaiter()
            waiting.countDown()
            holder.get(30, TimeUnit.SECONDS)
            return answered.get(30, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }
    }

    /** Waits until a statement on org_invitations waits on a row lock — the call [whileLocked] runs, at its FOR UPDATE. */
    private fun awaitLockWaiter() {
        val deadline = Instant.now().plusSeconds(20)
        while (Instant.now().isBefore(deadline)) {
            val waiters =
                jdbc.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query ILIKE '%org_invitations%'",
                    Int::class.java,
                )
            if (waiters != null && waiters > 0) return
            Thread.sleep(20)
        }
        error("No statement waited on the invitation's row lock")
    }

    /** A POST of [body] to [path] from [client], with no token: a public endpoint as one client reaches it. */
    private fun fromClient(
        client: String,
        path: String,
        body: String,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Content-Type", "application/json")
                .header("X-Forwarded-For", client)
                .POST(HttpRequest.BodyPublishers.ofString(body))
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    @Test
    fun `the addressee answers by the invitation's id, which names nobody else's, and sends a token or an id - one of them`() {
        val toStranger = invite(boss, stranger)
        val toJordan = invite(boss, jordan)

        val notTheirs = answer(stranger, "decline", """{"invitationId":"${idOf(toJordan)}"}""")
        assertThat(notTheirs.statusCode()).isEqualTo(404)
        assertThat(notTheirs.json().path("code").asText()).isEqualTo("INVITATION_INVALID")
        assertThat(answer(stranger, "accept", """{"invitationId":"${UUID.randomUUID()}"}""").statusCode()).isEqualTo(404)
        assertThat(answer(stranger, "accept", """{"token":"${tokenOf(toStranger)}","invitationId":"${idOf(toStranger)}"}""").statusCode())
            .isEqualTo(400)
        assertThat(answer(stranger, "accept", "{}").statusCode()).isEqualTo(400)

        assertThat(answer(stranger, "decline", """{"invitationId":"${idOf(toStranger)}"}""").statusCode()).isEqualTo(204)

        val row = invitations.findById(idOf(toStranger)).get()
        assertThat(row.status).isEqualTo(InvitationStatus.DECLINED)
        assertThat(row.statusChangedBy).isEqualTo(idOf(stranger))
        assertThat(auditRow("decline-invitation")).isEqualTo(stranger to "Declined the invitation to Acme")
        assertThat(invitations.findById(idOf(toJordan)).get().status).isEqualTo(InvitationStatus.PENDING)
    }

    @Test
    fun `a suspended organization takes nobody and keeps the invitation, an archived project is skipped and named, a deleted one is gone`() {
        val created = invite(boss, stranger, projects = """[{"projectId":"$web","roles":["DEVELOPER"]},{"projectId":"$api","roles":["LEAD"]}]""")
        jdbc.update("UPDATE organizations SET status = 'SUSPENDED' WHERE id = ?", acme)

        val suspended = answer(stranger, "accept", """{"token":"${tokenOf(created)}"}""")

        assertThat(suspended.statusCode()).isEqualTo(409)
        assertThat(suspended.json().path("code").asText()).isEqualTo("ORG_NOT_ACTIVE")
        assertThat(suspended.json().path("message").asText()).isEqualTo("Acme can't take new members right now.")
        assertThat(invitations.findById(idOf(created)).get().status).isEqualTo(InvitationStatus.PENDING)
        jdbc.update("UPDATE organizations SET status = 'ACTIVE' WHERE id = ?", acme)

        jdbc.update("UPDATE projects SET archived_at = now() WHERE id = ?", web)
        val accepted = answer(stranger, "accept", """{"token":"${tokenOf(created)}"}""")

        assertThat(accepted.statusCode()).describedAs(accepted.body()).isEqualTo(200)
        assertThat(accepted.json().path("skippedProjects").map(JsonNode::asText)).containsExactly("Web")
        assertThat(accepted.json().path("redirectTo").asText()).isEqualTo("/o/${fixture.acme.slug}/p/api")
        assertThat(rolesIn(stranger, web)).isEmpty()
        assertThat(rolesIn(stranger, api)).containsExactly(Roles.LEAD)

        val other = invite(boss, jordan, projects = """[{"projectId":"$api","roles":["DEVELOPER"]}]""")
        jdbc.update("DELETE FROM project_members WHERE project_id = ?", api)
        projects.deleteById(api)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM org_invitation_projects WHERE invitation_id = ?", Int::class.java, idOf(other)))
            .isZero()
    }

    @Test
    fun `a person in no organization reaches accept and decline, and nothing else under the invitation paths`() {
        for ((method, path) in listOf(
            "GET" to "/api/invitations/anything",
            "POST" to "/api/invitations/anything",
            "GET" to "/api/invitations/accept",
        )) {
            val refused = call(stranger, method, path, if (method == "POST") "{}" else null)
            assertThat(refused.statusCode()).describedAs("$method $path").isEqualTo(403)
            assertThat(refused.json().path("code").asText()).describedAs("$method $path").isEqualTo("NOT_A_MEMBER")
        }
        assertThat(answer(stranger, "accept", """{"token":"not-a-token"}""").json().path("code").asText()).isEqualTo("INVITATION_INVALID")
        assertThat(answer(stranger, "decline", """{"token":"not-a-token"}""").json().path("code").asText()).isEqualTo("INVITATION_INVALID")
        assertThat(call(null, "POST", "/api/invitations/accept", """{"token":"not-a-token"}""").statusCode()).isEqualTo(401)
    }

    /** One person's two accepts take turns on their account's row, and both organizations take them. */
    @Test
    fun `two organizations' invitations accepted at once by one person - both join, one at a time`() {
        val toAcme = tokenOf(invite(boss, stranger))
        val toGlobex = tokenOf(invite(globexBoss, stranger, projects = """[{"projectId":"${fixture.globexWeb.projectId}","roles":["DEVELOPER"]}]"""))
        val pool = Executors.newFixedThreadPool(2)
        try {
            val start = CountDownLatch(1)
            val calls =
                listOf(toAcme, toGlobex).map { token ->
                    pool.submit(
                        Callable {
                            start.await()
                            answer(stranger, "accept", """{"token":"$token"}""")
                        },
                    )
                }
            start.countDown()
            val answers = calls.map { it.get(30, TimeUnit.SECONDS) }

            assertThat(answers.map { it.statusCode() }).describedAs(answers.map { it.body() }.toString()).containsOnly(200)
            assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(stranger)).map { it.orgId })
                .containsExactlyInAnyOrder(acme, fixture.globex.id)
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * An invitation accepted while the same person makes an organization of
     * their own. The two ways in take turns on the person's account row, so both are made, never a 500, and no organization
     * is left without its member.
     */
    @Test
    fun `an invitation accepted while the person makes an organization of their own - both are made, one at a time`(
        @TempDir repos: File,
    ) {
        setPlatform(PlatformSettingKeys.SIGNUP_MODE, "OPEN")
        setPlatform(DeliverySettingKeys.REPOS_BASE_PATH, repos.absolutePath)
        val toAcme = tokenOf(invite(boss, stranger))
        val strangerId = idOf(stranger)
        val newOrganization = """{"name":"Org B $tag","website":"","project":{"name":"Web","key":"web"}}"""
        val pool = Executors.newFixedThreadPool(2)
        try {
            val start = CountDownLatch(1)
            val calls =
                listOf(
                    { answer(stranger, "accept", """{"token":"$toAcme"}""") },
                    { call(stranger, "POST", "/api/organizations", newOrganization) },
                ).map { request ->
                    pool.submit(
                        Callable {
                            start.await()
                            request()
                        },
                    )
                }
            start.countDown()
            val answers = calls.map { it.get(60, TimeUnit.SECONDS) }

            val bodies = answers.map { it.body() }.toString()
            assertThat(answers.map { it.statusCode() }).describedAs(bodies).containsExactly(200, 201)
            assertThat(jdbc.queryForObject("SELECT count(*) FROM org_members WHERE user_id = ?", Int::class.java, strangerId)).isEqualTo(2)
            assertThat(
                jdbc.queryForObject(
                    "SELECT count(*) FROM organizations o WHERE o.created_by = ? AND NOT EXISTS (SELECT 1 FROM org_members m WHERE m.org_id = o.id)",
                    Int::class.java,
                    strangerId,
                ),
            ).describedAs("no organization is left without its member").isZero()
        } finally {
            pool.shutdownNow()
            for (org in jdbc.queryForList("SELECT id FROM organizations WHERE created_by = ?", UUID::class.java, strangerId)) {
                jdbc.update("DELETE FROM audit_logs WHERE org_id = ?", org)
                jdbc.update("DELETE FROM organizations WHERE id = ?", org)
            }
        }
    }

    @Test
    fun `while sign-up is CLOSED a form newcomer with the invitation's token makes an account, confirms it and accepts by id`() {
        setPlatform(PlatformSettingKeys.SIGNUP_MODE, "CLOSED")
        val created = invite(boss, jordan)

        val signedUp = call(null, "POST", "/api/auth/signup", """{"name":"Jordan Ellis","email":"$jordan","invitationToken":"${tokenOf(created)}"}""")

        assertThat(signedUp.statusCode()).describedAs(signedUp.body()).isEqualTo(202)
        val account = users.findByEmail(jordan)!!
        assertThat(account.emailVerifiedAt).describedAs("the invitation's link confirms nothing").isNull()
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(account.id!!).singleOrNull()).isNull()
        val verifyLink = capture.awaitSentTo(jordan, 2).mapNotNull { it.message.link }.single { "/verify-email#token=" in it }
        val early = answer(jordan, "accept", """{"token":"${tokenOf(created)}"}""")
        assertThat(early.statusCode()).isEqualTo(403)
        assertThat(early.json().path("code").asText()).isEqualTo("EMAIL_NOT_VERIFIED")
        val unconfirmedMe = call(jordan, "GET", "/api/auth/me").json()
        assertThat(unconfirmedMe.path("onboarding").asText()).isEqualTo("VERIFY_EMAIL")
        assertThat(unconfirmedMe.path("invitations").size()).isZero()

        val verified =
            call(null, "POST", "/api/auth/email/verify", """{"token":"${verifyLink.substringAfter("#token=")}","password":"correct horse battery"}""")
        assertThat(verified.statusCode()).describedAs(verified.body()).isEqualTo(200)
        val me = call(jordan, "GET", "/api/auth/me").json()

        assertThat(me.path("onboarding").asText()).isEqualTo("INVITED")
        val summary = me.path("invitations").single()
        assertThat(summary.path("id").asText()).isEqualTo(idOf(created).toString())
        assertThat(summary.path("organizationName").asText()).isEqualTo("Acme")
        assertThat(summary.path("invitedBy").asText()).isEqualTo("Bea Boss")
        assertThat(summary.path("orgRole").asText()).isEqualTo("MEMBER")
        assertThat(summary.path("projects").map { it.path("key").asText() to it.path("roles").map(JsonNode::asText) })
            .containsExactly("web" to listOf("DEVELOPER"))
        assertThat(summary.has("token")).isFalse()
        assertThat(summary.has("expiresAt")).isTrue()
        val accepted = answer(jordan, "accept", """{"invitationId":"${idOf(created)}"}""")
        assertThat(accepted.statusCode()).describedAs(accepted.body()).isEqualTo(200)
        assertThat(call(jordan, "GET", "/api/auth/me").json().path("invitations").size()).isZero()
    }

    @Test
    fun `while sign-up is CLOSED the form refuses alike with no token, a wrong one, and another address's`() {
        setPlatform(PlatformSettingKeys.SIGNUP_MODE, "CLOSED")
        val forSam = tokenOf(invite(boss, sam))
        val tokens = listOf(null, EmailTokens.newToken(java.security.SecureRandom()), "not-a-token", forSam)

        for (token in tokens) {
            val field = token?.let { ""","invitationToken":"$it"""" }.orEmpty()
            val refused = call(null, "POST", "/api/auth/signup", """{"name":"Jordan Ellis","email":"$jordan"$field}""")

            assertThat(refused.statusCode()).describedAs(token).isEqualTo(403)
            assertThat(refused.json().path("code").asText()).isEqualTo("SIGNUP_CLOSED")
            assertThat(refused.json().path("message").asText()).isEqualTo("Cruise isn't open for new accounts yet.")
        }
        assertThat(users.findByEmail(jordan)).isNull()
    }

    /** Suspending an organization stops its invitations from opening a CLOSED sign-up too. */
    @Test
    fun `while sign-up is CLOSED a suspended organization's invitation makes no account - by the form or by Google`() {
        setPlatform(PlatformSettingKeys.SIGNUP_MODE, "CLOSED")
        val token = tokenOf(invite(boss, jordan))
        val form = """{"name":"Jordan Ellis","email":"$jordan","invitationToken":"$token"}"""
        jdbc.update("UPDATE organizations SET status = 'SUSPENDED' WHERE id = ?", acme)

        val refused = call(null, "POST", "/api/auth/signup", form)

        assertThat(refused.statusCode()).describedAs(refused.body()).isEqualTo(403)
        assertThat(refused.json().path("code").asText()).isEqualTo("SIGNUP_CLOSED")
        assertThat(googleSignIn(jordan)).contains("/login?error=signup_closed")
        assertThat(users.findByEmail(jordan)).isNull()
        jdbc.update("UPDATE organizations SET status = 'ACTIVE' WHERE id = ?", acme)
        assertThat(call(null, "POST", "/api/auth/signup", form).statusCode()).describedAs("active again").isEqualTo(202)
    }

    /** A token longer than a link's is refused before anything is read, and every token tried while CLOSED is counted first. */
    @Test
    fun `while sign-up is CLOSED a token longer than a link's is a bad request, and the tokens tried are counted before any is looked up`() {
        setPlatform(PlatformSettingKeys.SIGNUP_MODE, "CLOSED")
        val long = call(null, "POST", "/api/auth/signup", """{"name":"Jordan Ellis","email":"$jordan","invitationToken":"${"A".repeat(44)}"}""")
        assertThat(long.statusCode()).isEqualTo(400)
        assertThat(
            long
                .json()
                .path("errors")
                .path("invitationToken")
                .asText(),
        ).isEqualTo("An invitation's token of 43 characters at most")

        val answers =
            (0..SignUpLimits.SIGN_UPS_PER_ADDRESS).map {
                val guess = EmailTokens.newToken(java.security.SecureRandom())
                call(null, "POST", "/api/auth/signup", """{"name":"Jordan Ellis","email":"$jordan","invitationToken":"$guess"}""").statusCode()
            }

        assertThat(answers).containsExactly(403, 403, 403, 429)
    }

    /** The card and `/api/auth/me` name the inviter, never by address; the manager's own tab may show it. */
    @Test
    fun `an inviter with no name is named by address nowhere the addressee looks - not on the card, not in me`() {
        val nameless = "inv-nameless-$tag@acme.example"
        join.join(user(nameless, "", ""), acme, manager = true)
        val created = invite(nameless, jordan)
        assertThat(created.statusCode()).describedAs(created.body()).isEqualTo(201)

        val card = preview(tokenOf(created)).json()
        jordanAccount()
        val me = call(jordan, "GET", "/api/auth/me").json()

        assertThat(card.path("invitedBy").isTextual).isFalse()
        assertThat(card.toString()).doesNotContain(nameless)
        assertThat(
            me
                .path("invitations")
                .single()
                .path("invitedBy")
                .isTextual,
        ).isFalse()
        assertThat(me.toString()).doesNotContain(nameless)
        assertThat(
            created
                .json()
                .path("invitation")
                .path("invitedBy")
                .path("name")
                .asText(),
        ).isEqualTo(nameless)
        assertThat(
            capture
                .awaitSentTo(jordan)
                .single()
                .message.subject,
        ).isEqualTo("$nameless invited you to Acme on Cruise")
    }

    @Test
    fun `while sign-up is CLOSED a Google newcomer with an open invitation gets an account, one without does not`() {
        setPlatform(PlatformSettingKeys.SIGNUP_MODE, "CLOSED")
        val token = tokenOf(invite(boss, jordan))

        assertThat(googleSignIn(sam)).contains("/login?error=signup_closed")
        assertThat(users.findByEmail(sam)).isNull()
        assertThat(googleSignIn(jordan)).contains("/oauth2/callback?code=")

        val account = users.findByEmail(jordan)!!
        assertThat(account.emailVerifiedAt).isNotNull()
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(account.id!!).singleOrNull()).describedAs("signing in joins nothing").isNull()
        assertThat(call(jordan, "GET", "/api/auth/me").json().path("onboarding").asText()).isEqualTo("INVITED")
        assertThat(answer(jordan, "accept", """{"token":"$token"}""").statusCode()).isEqualTo(200)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(account.id!!).singleOrNull()!!.orgId).isEqualTo(acme)
    }

    @Test
    fun `me lists a confirmed outsider's open invitations of active organizations, and puts them before the sign-up mode`() {
        val unconfirmed = "inv-unconfirmed-$tag@acme.example"
        user(unconfirmed, "Una", "Firmed", verified = false)
        invite(boss, unconfirmed)
        jdbc.update("UPDATE organizations SET qa_enabled = true WHERE id = ?", fixture.globex.id)
        invite(globexBoss, stranger, projects = """[{"projectId":"${fixture.globexWeb.projectId}","roles":["QA"]}]""")
        invite(boss, stranger, orgRole = "MANAGER", projects = "[]")

        for (mode in listOf("INVITE_ONLY", "OPEN", "CLOSED")) {
            setPlatform(PlatformSettingKeys.SIGNUP_MODE, mode)
            assertThat(call(unconfirmed, "GET", "/api/auth/me").json().path("onboarding").asText()).describedAs(mode).isEqualTo("VERIFY_EMAIL")
            val me = call(stranger, "GET", "/api/auth/me").json()
            assertThat(me.path("onboarding").asText()).describedAs(mode).isEqualTo("INVITED")
            assertThat(me.path("invitations").map { it.path("organizationName").asText() to it.path("orgRole").asText() })
                .containsExactly("Globex" to "MEMBER", "Acme" to "MANAGER")
        }

        jdbc.update("UPDATE organizations SET status = 'SUSPENDED' WHERE id = ?", fixture.globex.id)
        assertThat(call(stranger, "GET", "/api/auth/me").json().path("invitations").map { it.path("organizationName").asText() })
            .describedAs("a suspended organization's invitation is not offered")
            .containsExactly("Acme")
        jdbc.update("UPDATE org_invitations SET status = 'REVOKED' WHERE email = ?", stranger)
        setPlatform(PlatformSettingKeys.SIGNUP_MODE, "INVITE_ONLY")
        assertThat(call(stranger, "GET", "/api/auth/me").json().path("onboarding").asText()).isEqualTo("WAIT_FOR_INVITATION")
        setPlatform(PlatformSettingKeys.SIGNUP_MODE, "OPEN")
        assertThat(call(stranger, "GET", "/api/auth/me").json().path("onboarding").asText()).isEqualTo("CREATE_ORGANIZATION")
        val member = call(dev, "GET", "/api/auth/me").json()
        assertThat(member.path("onboarding").isNull).isTrue()
        assertThat(member.path("invitations").size()).isZero()
    }

    /**
     * A member is told of the open invitations to their address too — the switcher's "Invitations (n)" — but not of one
     * to an organization they belong to already, whose accept would only answer so.
     */
    @Test
    fun `me lists a member's open invitations of other organizations, and none of their own organization`() {
        invite(globexBoss, dev, projects = """[{"projectId":"${fixture.globexWeb.projectId}","roles":["DEVELOPER"]}]""")
        invite(boss, stranger)
        invite(globexBoss, stranger, projects = """[{"projectId":"${fixture.globexWeb.projectId}","roles":["DEVELOPER"]}]""")
        join.join(users.findByEmail(stranger)!!, acme, projects = mapOf(api to setOf(Roles.QA)))

        val danaMe = call(dev, "GET", "/api/auth/me").json()
        val stanMe = call(stranger, "GET", "/api/auth/me").json()

        assertThat(danaMe.path("invitations").map { it.path("organizationName").asText() }).containsExactly("Globex")
        assertThat(danaMe.path("onboarding").isNull).isTrue()
        assertThat(stanMe.path("invitations").map { it.path("organizationName").asText() })
            .describedAs("Acme's is theirs already")
            .containsExactly("Globex")
    }

    /**
     * A member whose every organization is suspended still answers an invitation from another — their requests
     * would be refused ORG_NOT_ACTIVE, which the membership actions run past as nobody — while sign-up is closed too. Until
     * then they are a person in no organization for creating one, which a closed sign-up refuses; a member of an active
     * one after.
     */
    @Test
    fun `a member whose only organization is suspended accepts another organization's invitation`() {
        setPlatform(PlatformSettingKeys.SIGNUP_MODE, "CLOSED")
        val toGlobex = tokenOf(invite(globexBoss, dev, projects = """[{"projectId":"${fixture.globexWeb.projectId}","roles":["DEVELOPER"]}]"""))
        jdbc.update("UPDATE organizations SET status = 'SUSPENDED' WHERE id = ?", acme)

        assertThat(call(dev, "GET", "/api/org").statusCode()).describedAs("their organization's pages").isEqualTo(403)
        val before = call(dev, "GET", "/api/auth/me").json()
        assertThat(before.path("invitations").map { it.path("organizationName").asText() }).containsExactly("Globex")
        assertThat(before.path("canCreateOrganization").asBoolean()).describedAs("every organization suspended, sign-up closed").isFalse()
        val accepted = answer(dev, "accept", """{"token":"$toGlobex"}""")

        assertThat(accepted.statusCode()).describedAs(accepted.body()).isEqualTo(200)
        assertThat(members.findAllByUserIdOrderByCreatedAtAscIdAsc(idOf(dev)).map { it.orgId }).containsExactly(acme, fixture.globex.id)
        assertThat(call(dev, "GET", "/api/org").statusCode()).describedAs("the request now runs in Globex").isEqualTo(200)
        assertThat(call(dev, "GET", "/api/auth/me").json().path("canCreateOrganization").asBoolean()).describedAs("an active one's").isTrue()
        jdbc.update("UPDATE organizations SET status = 'ACTIVE' WHERE id = ?", acme)
    }

    // Helpers, for the scenarios here and the ones of later tasks.

    protected fun user(
        email: String,
        first: String,
        last: String,
        vararg onAccount: String,
        verified: Boolean = true,
        provider: AuthProvider = AuthProvider.GOOGLE,
    ): User {
        addresses += email
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        return users.save(
            User(
                email = email,
                firstName = first,
                lastName = last,
                authProvider = provider,
                roles = held,
                emailVerifiedAt = if (verified) Instant.now() else null,
            ),
        )
    }

    /** Jordan's account — confirmed, in no organization — made now; answers the address. */
    protected fun jordanAccount(): String {
        if (users.findByEmail(jordan) == null) user(jordan, "Jordan", "Ellis")
        return jordan
    }

    /** The project roles [email] holds in [projectId] — through their membership of its organization; empty when they have no access to it. */
    protected fun rolesIn(
        email: String,
        projectId: UUID,
    ): List<String> {
        val orgId = projects.findById(projectId).orElseThrow().orgId
        val member = members.findByOrgIdAndUserId(orgId, idOf(email)) ?: return emptyList()
        return projectMembers.findWithRoles(member.id!!, listOf(projectId)).flatMap { row -> row.roles.map { it.name } }
    }

    /** Who did the newest [action] filed in Acme, and its summary. */
    protected fun auditRow(action: String): Pair<String, String>? =
        jdbc
            .queryForList(
                "SELECT username, details FROM audit_logs WHERE org_id = ? AND action = ? ORDER BY timestamp DESC LIMIT 1",
                acme,
                action,
            ).singleOrNull()
            ?.let { it["username"] as String to json.readTree(it["details"] as String).path("summary").asText() }

    /**
     * Google signs [address] in, verified, from the Google Workspace of [hostedDomain] — through the portal's own handler, as a
     * browser's sign-in reaches it; answers where the browser is sent.
     */
    protected fun googleSignIn(
        address: String,
        hostedDomain: String = "acme.example",
    ): String {
        addresses += address
        val idToken =
            OidcIdToken
                .withTokenValue("id-token")
                .subject("google-$address")
                .claim("email", address)
                .claim("email_verified", true)
                .claim("hd", hostedDomain)
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(3600))
                .build()
        val authorities = listOf(SimpleGrantedAuthority("OIDC_USER"))
        val response = MockHttpServletResponse()
        google.onAuthenticationSuccess(
            MockHttpServletRequest(),
            response,
            OAuth2AuthenticationToken(DefaultOidcUser(authorities, idToken), authorities, "google"),
        )
        return requireNotNull(response.redirectedUrl)
    }

    protected fun idOf(email: String): UUID = users.findByEmail(email)!!.id!!

    /** The invitation a create answered. */
    protected fun idOf(response: HttpResponse<String>): UUID =
        UUID.fromString(
            response
                .json()
                .path("invitation")
                .path("id")
                .asText(),
        )

    /** The invitation of a listed row. */
    protected fun idOf(row: JsonNode): UUID = UUID.fromString(row.path("id").asText())

    /** [manager]'s invitation of [email] into their organization. */
    protected fun invite(
        manager: String,
        email: String,
        orgRole: String = "MEMBER",
        projects: String = """[{"projectId":"$web","roles":["DEVELOPER"]}]""",
    ): HttpResponse<String> {
        addresses += email.trim().lowercase()
        return call(manager, "POST", "/api/org/invitations", """{"email":"$email","orgRole":"$orgRole","projects":$projects}""")
    }

    /** The link's token of a create's or a resend's answer. */
    protected fun tokenOf(response: HttpResponse<String>): String =
        response
            .json()
            .path("link")
            .asText()
            .substringAfter("#token=")

    /** A call of [email]'s as the UI makes it: a token of theirs, no project named unless [headers] name one. */
    protected fun call(
        email: String?,
        method: String,
        path: String,
        body: String? = null,
        headers: Array<Pair<String, String>> = emptyArray(),
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base$path"))
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        headers.forEach { (name, value) -> request.header(name, value) }
        email?.let { request.header("Authorization", "Bearer ${tokens.accessTokenOf(it, users)}") }
        // A client of its own for every call, as a proxy forwards it: the card counts 10 a minute per client.
        request.header("X-Forwarded-For", nextClient())
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    /** [email]'s answer [action] — accept or decline — of the invitation [body] names. */
    protected fun answer(
        email: String,
        action: String,
        body: String,
    ): HttpResponse<String> = call(email, "POST", "/api/invitations/$action", body)

    /** The card of the invitation [token] names, as anybody reads it — with [authorization] sent, if any. */
    protected fun preview(
        token: String,
        authorization: String? = null,
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("$base/api/invitations/preview"))
                .header("Content-Type", "application/json")
                .header("X-Forwarded-For", nextClient())
                .POST(HttpRequest.BodyPublishers.ofString("""{"token":"$token"}"""))
        authorization?.let { request.header("Authorization", it) }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    protected fun HttpResponse<String>.json(): JsonNode = json.readTree(body())

    /** The summary of the newest audit row of [action] done in Acme. */
    protected fun auditSummary(action: String): String? =
        jdbc
            .queryForList(
                "SELECT details FROM audit_logs WHERE org_id = ? AND action = ? AND outcome = 'SUCCESS' ORDER BY timestamp DESC LIMIT 1",
                String::class.java,
                acme,
                action,
            ).singleOrNull()
            ?.let { json.readTree(it).path("summary").asText() }

    /** [key]'s platform row set to [value] for this test; put back after it. */
    protected fun setPlatform(
        key: String,
        value: String,
    ) {
        if (key !in changed) {
            changed[key] =
                jdbc
                    .queryForList("SELECT value FROM settings WHERE key = ? AND org_id IS NULL AND project_id IS NULL", String::class.java, key)
                    .singleOrNull()
        }
        writePlatform(key, value)
    }

    private fun writePlatform(
        key: String,
        value: String?,
    ) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL AND project_id IS NULL", value, key)
        settings.evict()
    }

    /** A create's answer for [address] with what differs by nature taken out: ids, times, the link and the address. */
    private fun comparable(
        body: JsonNode,
        address: String,
    ): String {
        val copy = body.deepCopy<ObjectNode>()
        copy.remove("link")
        val item = copy.path("invitation") as ObjectNode
        listOf("id", "createdAt", "expiresAt", "sentAt").forEach(item::remove)
        item.put("email", item.path("email").asText().replace(address, "x"))
        return copy.toString()
    }

    protected companion object {
        private val CLIENTS = AtomicInteger()

        /** A client address no other call used: 198.18.0.0/15, the range set aside for tests of networks. */
        fun nextClient(): String = CLIENTS.incrementAndGet().let { "198.18.${it / 250 % 250}.${it % 250 + 1}" }
    }
}
