package com.synder.cruise.integration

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
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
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
 * Organization B's connections, end to end: Acme's manager cannot save a Jira address that
 * is not https, and Test connection of a Jira on the server's own machine answers the policy's sentence with no connection
 * made. The context is OrganizationGatesIntegrationTest's — a real port.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class OutboundAddressIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var settingsRows: SettingsRepository

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val boss = "outbound-boss@acme.example"
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private lateinit var fixture: TenancyFixture

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "outbound")
        val bea =
            users.save(
                User(email = boss, authProvider = AuthProvider.GOOGLE, roles = mutableSetOf(requireNotNull(roles.findByName(Roles.USER)))),
            )
        TenancyMembers(members, projectMembers, roles).join(bea, fixture.acme.id!!, manager = true)
    }

    @AfterEach
    fun tearDown() {
        // The settings saves are audited in Acme: gone before Acme is (TenancyMigrationIntegrationTest checks no audit row is left without one).
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", fixture.acme.id, fixture.globex.id)
        users.findByEmail(boss)?.let(users::delete)
        fixture.close()
        resolver.evict()
    }

    @Test
    fun `Test connection of a Jira on the server's own machine answers the sentence, and nothing connects to it`() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { jira ->
            assertThat(put(IntegrationKeys.JIRA_URL, "https://127.0.0.1:${jira.localPort}").statusCode()).isEqualTo(200)
            orgRow(IntegrationKeys.JIRA_EMAIL, "bot@acme.example")
            orgRow(IntegrationKeys.JIRA_TOKEN, "a-token")

            val tested = call("GET", "/api/integrations/health/jira?level=ORG")

            assertThat(tested.statusCode()).isEqualTo(200)
            assertThat(tested.json().path("status").asText()).isEqualTo("DOWN")
            assertThat(tested.json().path("reason").asText())
                .isEqualTo("Cruise only reaches public https addresses for Acme: 127.0.0.1 is not a public address")
            jira.soTimeout = 200
            assertThatThrownBy { jira.accept() }.describedAs("no connection was made").isInstanceOf(SocketTimeoutException::class.java)
        }
    }

    @Test
    fun `an organization's Jira address that is not https is refused when it is saved, the field named`() {
        val saved = put(IntegrationKeys.JIRA_URL, "http://jira.acme.example")

        assertThat(saved.statusCode()).isEqualTo(400)
        assertThat(saved.json().path("message").asText())
            .isEqualTo("JIRA_URL must start with https:// — Cruise reaches an organization's services over https only")
    }

    private fun put(
        key: String,
        value: String,
    ) = call("PUT", "/api/settings/entries/$key?level=ORG", """{"value":"$value"}""")

    private fun orgRow(
        key: String,
        value: String,
    ) = settingsRows.save(SettingsEntry(key, value, SettingsCategory.INTEGRATION_TOKEN, orgId = fixture.acme.id)).also { resolver.evict() }

    /** A call of Bea's as the UI makes it in Acme's web project. */
    private fun call(
        method: String,
        path: String,
        body: String? = null,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("http://localhost:${environment.getRequiredProperty("local.server.port")}$path"))
                .header("Authorization", "Bearer ${tokens.accessTokenOf(boss, users)}")
                .header("X-Cruise-Project", fixture.acmeWeb.projectId.toString())
                .header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun HttpResponse<String>.json(): JsonNode = json.readTree(body())
}
