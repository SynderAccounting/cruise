package com.synder.cruise.tenancy

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.SessionTimeLimit
import com.synder.cruise.delivery.service.TestServerUrl
import com.synder.cruise.integration.OutboundAddressPolicy
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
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
 * What the seed organization had by code it now has by a row of its own —
 * its test-server address pattern and its outbound exemption — so it behaves as before, while
 * another organization has neither; the exemption is a platform admin's switch, audited in the platform's log. And the
 * server's own wall clock of a session is seeded.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class NoCompanyDefaultsIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var addresses: OutboundAddressPolicy

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var dataSource: DataSource

    private val admin = "no-company-defaults-admin@platform.example"
    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "no-company-defaults")
        val held = listOf(Roles.USER, Roles.ADMIN).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        users.save(User(email = admin, firstName = "Plat", lastName = "Form", authProvider = AuthProvider.GOOGLE, roles = held))
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE username = ?", admin)
        users.findByEmail(admin)?.let(users::delete)
        fixture.close()
    }

    @Test
    fun `the seed organization's test server is an address by its own row's pattern, and another organization has none`() {
        val row =
            jdbc.queryForMap(
                "SELECT value, project_id FROM settings WHERE key = ? AND org_id = ?",
                DeliverySettingKeys.QA_TEST_SERVER_URL,
                SeedTenancy.ORG_ID,
            )
        val pattern = row["value"] as String
        assertThat(pattern).startsWith("http").contains(TestServerUrl.NUMBER, TestServerUrl.NAME)
        assertThat(row["project_id"]).describedAs("the seed organization's own row").isNull()
        for (label in listOf("Stage-12", "STAGE-1", " Stage-2 ")) {
            val address = pattern.replace(TestServerUrl.NUMBER, label.trim().substringAfter('-')).replace(TestServerUrl.NAME, "stage")
            assertThat(TenantContext.run(TestTenancy.SEED) { TestServerUrl.from(label, settings) }).describedAs(label).isEqualTo(address)
            assertThat(TenantContext.run(fixture.acmeWeb) { TestServerUrl.from(label, settings) }).describedAs(label).isNull()
        }
    }

    @Test
    fun `the seed organization is exempt from the outbound checks by its flag, every other organization is held to them`() {
        assertThat(organizations.findById(SeedTenancy.ORG_ID).get().outboundExempt).isTrue()
        assertThat(organizations.findById(fixture.acme.id!!).get().outboundExempt).isFalse()
        assertThat(TenantContext.run(TestTenancy.SEED) { addresses.applies() }).isFalse()
        assertThat(TenantContext.run(fixture.acmeWeb) { addresses.applies() }).isTrue()
    }

    @Test
    fun `a platform admin exempts an organization and takes it back, each change in the platform audit`() {
        val acme = fixture.acme.id!!

        val on = put("/api/admin/organizations/$acme/outbound-exempt", """{"enabled":true}""")

        assertThat(on.statusCode()).describedAs(on.body()).isEqualTo(200)
        assertThat(json.readTree(on.body()).path("outboundExempt").asBoolean()).isTrue()
        assertThat(TenantContext.run(fixture.acmeWeb) { addresses.applies() }).describedAs("read again at once").isFalse()
        assertThat(
            json.readTree(get("/api/admin/organizations/$acme").body()).path("outboundExempt").asBoolean(),
        ).isTrue()

        val off = put("/api/admin/organizations/$acme/outbound-exempt", """{"enabled":false}""")

        assertThat(off.statusCode()).isEqualTo(200)
        assertThat(TenantContext.run(fixture.acmeWeb) { addresses.applies() }).isTrue()
        val audit =
            jdbc.queryForList(
                "SELECT module, org_id, details, target_entity, target_id FROM audit_logs " +
                    "WHERE username = ? AND action = 'set-organization-outbound-exempt' ORDER BY timestamp",
                admin,
            )
        assertThat(audit).hasSize(2)
        assertThat(audit.map { it["module"] }).containsOnly("platform")
        assertThat(audit.map { it["org_id"] }).containsOnly(null)
        assertThat(audit.map { it["target_entity"] to it["target_id"] }).containsOnly("organization" to acme.toString())
        assertThat(audit[0]["details"] as String).contains("Outbound address checks of Acme off: it may reach any address")
        assertThat(audit[1]["details"] as String).contains("Outbound address checks of Acme on: public https addresses only")
        assertThat(put("/api/admin/organizations/$acme/outbound-exempt", "{}").statusCode()).isEqualTo(400)
    }

    /**
     * Staying open without a member and not being offered the checklist were the seed organization's by its
     * id in the code; they are its flags now, and every other organization has both rules as it had them.
     */
    @Test
    fun `the seed organization stays open without a member and is not offered its checklist by its flags, another organization has neither`() {
        val seed = organizations.findById(SeedTenancy.ORG_ID).get()
        assertThat(seed.closesWithLastMember).isFalse()
        assertThat(seed.checklistSuggested).isFalse()
        val acme = organizations.findById(fixture.acme.id!!).get()
        assertThat(acme.closesWithLastMember).describedAs("an organization made since").isTrue()
        assertThat(acme.checklistSuggested).describedAs("an organization made since").isTrue()
    }

    /**
     * The seed organization may run Codex and Gemini by subscription by its flag,
     * every other organization by their API keys; a platform admin allows an organization and takes it back, each change
     * in the platform audit.
     */
    @Test
    fun `the seed organization may run Codex and Gemini by subscription by its flag, and a platform admin allows another organization`() {
        val acme = fixture.acme.id!!
        assertThat(organizations.findById(SeedTenancy.ORG_ID).get().engineSubscriptions).isTrue()
        assertThat(organizations.findById(acme).get().engineSubscriptions).isFalse()

        val on = put("/api/admin/organizations/$acme/engine-subscriptions", """{"enabled":true}""")

        assertThat(on.statusCode()).describedAs(on.body()).isEqualTo(200)
        assertThat(json.readTree(on.body()).path("engineSubscriptions").asBoolean()).isTrue()
        assertThat(json.readTree(get("/api/admin/organizations/$acme").body()).path("engineSubscriptions").asBoolean()).isTrue()
        assertThat(organizations.findById(acme).get().engineSubscriptions).isTrue()

        assertThat(put("/api/admin/organizations/$acme/engine-subscriptions", """{"enabled":false}""").statusCode()).isEqualTo(200)
        assertThat(organizations.findById(acme).get().engineSubscriptions).isFalse()
        val audit =
            jdbc.queryForList(
                "SELECT module, org_id, details, target_entity, target_id FROM audit_logs " +
                    "WHERE username = ? AND action = 'set-organization-engine-subscriptions' ORDER BY timestamp",
                admin,
            )
        assertThat(audit.map { it["details"] as String }).satisfiesExactly(
            { assertThat(it).contains("Codex and Gemini by subscription allowed in Acme") },
            { assertThat(it).contains("Codex and Gemini by subscription not allowed in Acme") },
        )
        assertThat(audit.map { it["target_entity"] to it["target_id"] }).containsOnly("organization" to acme.toString())
        assertThat(put("/api/admin/organizations/$acme/engine-subscriptions", "{}").statusCode()).isEqualTo(400)
    }

    @Test
    fun `the session wall clock is seeded as the server's own setting, four hours`() {
        assertThat(
            jdbc.queryForObject(
                "SELECT value FROM settings WHERE key = ? AND org_id IS NULL AND project_id IS NULL",
                String::class.java,
                DeliverySettingKeys.SESSION_MAX_MINUTES,
            ),
        ).isEqualTo("240")
        assertThat(TenantContext.run(fixture.acmeWeb) { SessionTimeLimit.of(settings) }).isEqualTo(Duration.ofHours(4))
    }

    private fun put(
        path: String,
        body: String,
    ): HttpResponse<String> = send(HttpRequest.newBuilder(URI("$base$path")).PUT(HttpRequest.BodyPublishers.ofString(body)))

    private fun get(path: String): HttpResponse<String> = send(HttpRequest.newBuilder(URI("$base$path")).GET())

    private fun send(request: HttpRequest.Builder): HttpResponse<String> =
        http.send(
            request
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer ${tokens.accessTokenOf(admin, users)}")
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )
}
