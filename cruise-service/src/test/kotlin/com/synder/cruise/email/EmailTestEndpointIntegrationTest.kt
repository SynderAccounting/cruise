package com.synder.cruise.email

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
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
 * "Send test email" over HTTP: a platform admin's alone — 403 for a manager who is not one, 401 for nobody — and
 * sent at once to the admin's own address whether sending is switched on or not, or answered `ok: false` with the reason
 * when the server is not set up. Audited in the platform's log, with no organization.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class EmailTestEndpointIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var capture: CapturingEmailSender

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val http = HttpClient.newHttpClient()

    private val admin = "email-test-admin@acme.example"
    private val manager = "email-test-manager@acme.example"

    @BeforeEach
    fun setUp() {
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(admin, Roles.USER, Roles.ADMIN), SeedTenancy.ORG_ID, projects = mapOf(SeedTenancy.PROJECT_ID to emptySet()))
        join.join(user(manager, Roles.USER), SeedTenancy.ORG_ID, manager = true, projects = mapOf(SeedTenancy.PROJECT_ID to emptySet()))
    }

    @AfterEach
    fun tearDown() {
        setPlatformValue(PlatformSettingKeys.EMAIL_SMTP_HOST, "")
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?)", admin, manager)
        listOf(admin, manager).forEach { address ->
            capture.forget(address)
            users.findByEmail(address)?.let(users::delete)
        }
    }

    private fun user(
        email: String,
        vararg roleNames: String,
    ) = users.save(
        User(email = email, authProvider = AuthProvider.GOOGLE, roles = roleNames.map { requireNotNull(roles.findByName(it)) }.toMutableSet()),
    )

    /** `POST /api/admin/email/test` as [email] — or as nobody signed in. */
    private fun sendTest(email: String?): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI("http://localhost:${environment.getRequiredProperty("local.server.port")}/api/admin/email/test"))
                .POST(HttpRequest.BodyPublishers.noBody())
        email?.let { request.header("Authorization", "Bearer ${tokens.accessTokenOf(it, users)}") }
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun HttpResponse<String>.json(): JsonNode = ObjectMapper().readTree(body())

    @Test
    fun `a manager who is no platform admin is refused, and nobody signed in is asked to sign in`() {
        assertThat(sendTest(manager).statusCode()).isEqualTo(403)
        assertThat(sendTest(null).statusCode()).isEqualTo(401)
        assertThat(capture.sentTo(manager)).isEmpty()
    }

    @Test
    fun `with no SMTP host set, the answer says so and nothing is sent`() {
        val answer = sendTest(admin)

        assertThat(answer.statusCode()).isEqualTo(200)
        assertThat(answer.json().path("ok").asBoolean(true)).isFalse()
        assertThat(answer.json().path("error").asText()).isEqualTo("No SMTP host is set")
        assertThat(capture.sentTo(admin)).isEmpty()
    }

    /** The credentials are checked before sending is switched on: the test goes out while it is off. */
    @Test
    fun `with a host set, the test goes to the admin at once, sending switched on or not, and is audited without an organization`() {
        setPlatformValue(PlatformSettingKeys.EMAIL_SMTP_HOST, "smtp.example.com")

        val answer = sendTest(admin)

        assertThat(answer.statusCode()).isEqualTo(200)
        assertThat(answer.json().path("ok").asBoolean(false)).isTrue()
        assertThat(answer.json().path("response").asText()).isEqualTo(CapturingEmailSender.REPLY)
        val sent = capture.sentTo(admin).single()
        assertThat(sent.message.subject).isEqualTo("Cruise test email")
        assertThat(sent.config.enabled).describedAs("sending is still switched off").isFalse()
        val audited =
            jdbc.queryForList("SELECT module, org_id FROM audit_logs WHERE username = ? AND action = 'send-test-email'", admin)
        assertThat(audited).hasSize(1)
        assertThat(audited.single()["module"]).isEqualTo("platform")
        assertThat(audited.single()["org_id"] as UUID?).isNull()
    }

    /** The platform row of [key] set as an administrator's save would leave it, the cached value forgotten. */
    private fun setPlatformValue(
        key: String,
        value: String,
    ) {
        jdbc.update("UPDATE settings SET value = ? WHERE key = ? AND org_id IS NULL AND project_id IS NULL", value, key)
        settings.evict()
    }
}
