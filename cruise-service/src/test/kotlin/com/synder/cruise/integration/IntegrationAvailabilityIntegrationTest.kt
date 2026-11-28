package com.synder.cruise.integration

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.domain.SettingsCategory.INTEGRATION_TOKEN
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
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
 * Integrations available per organization, over HTTP: the data API is restricted as the migrations leave it — the seed organization may
 * use it, Acme (a new organization, web and api) may not until a platform admin makes it available. Ada is a platform ADMIN
 * in Acme who manages nothing; Bea manages Acme; Cara manages the seed organization; Dan manages Globex.
 *
 * The context is AdminOrganizationsIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Tag("integration")
class IntegrationAvailabilityIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var settingsRows: SettingsRepository

    @Autowired lateinit var dataSource: DataSource

    private val ada = "integ-avail-ada@acme.example"
    private val bea = "integ-avail-bea@acme.example"
    private val cara = "integ-avail-cara@seed.example"
    private val dan = "integ-avail-dan@globex.example"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"
    private val acme get() = fixture.acme.id!!

    private val dataApiKeys = listOf(IntegrationKeys.DATA_API_TOKEN, SourceSettingKeys.DATA_API)

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "integ-avail")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(ada, Roles.ADMIN), acme)
        join.join(user(bea), acme, manager = true)
        join.join(user(cara), SeedTenancy.ORG_ID, manager = true)
        join.join(user(dan), fixture.globex.id!!, manager = true)
    }

    @AfterEach
    fun tearDown() {
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?, ?, ?)", ada, bea, cara, dan)
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", acme, fixture.globex.id)
        listOf(ada, bea, cara, dan).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    /** The migrations: the data API restricted on the platform, made available to the seed organization, whose own row holds the seeded address. */
    @Test
    fun `the data API is restricted, the seed organization may use it, and the seeded address is its own row`() {
        val restricted =
            jdbc.queryForList(
                "SELECT value FROM settings WHERE key = ? AND org_id IS NULL AND project_id IS NULL",
                String::class.java,
                PlatformSettingKeys.RESTRICTED_INTEGRATIONS,
            )
        assertThat(restricted).containsExactly("""["DATA_API"]""")
        val enabled = jdbc.queryForList("SELECT integration, enabled_by FROM org_integrations WHERE org_id = ?", SeedTenancy.ORG_ID)
        assertThat(enabled.map { it["integration"] to it["enabled_by"] }).containsExactly("DATA_API" to null)
        val dataApiRows = settingsRows.findAllByKey(SourceSettingKeys.DATA_API)
        assertThat(dataApiRows.filter { it.orgId == null }).describedAs("no platform default other organizations inherit").isEmpty()
        val seeded = ExampleSources.values.getValue(SourceSettingKeys.DATA_API)
        val seededAddress = requireNotNull(Regex(""""apiUrl":"[^"]+"""").find(seeded)).value
        assertThat(dataApiRows.single { it.orgId == SeedTenancy.ORG_ID && it.projectId == null }.value).contains(seededAddress)
    }

    @Test
    fun `a new organization neither sees nor writes the data API, and its connection is not tested`() {
        val organization = call(bea, "GET", "/api/settings/view?page=ORG").json()
        val project = call(bea, "GET", "/api/settings/view?page=PROJECT", project = "web").json()

        assertThat(
            keys(organization),
        ).doesNotContainAnyElementsOf(dataApiKeys).contains(IntegrationKeys.CONFLUENCE_TOKEN, SourceSettingKeys.CLOUDWATCH)
        assertThat(keys(project)).doesNotContainAnyElementsOf(dataApiKeys).contains(IntegrationKeys.JIRA_URL)
        assertThat(
            call(bea, "GET", "/api/org")
                .json()
                .path("capabilities")
                .path("integrations")
                .map { it.asText() },
        ).doesNotContain("DATA_API")
            .contains("JIRA", "CONFLUENCE", "CLOUDWATCH")

        refused(call(bea, "PUT", "/api/settings/entries/DATA_API_TOKEN?level=ORG", """{"value":"data-api-token"}"""))
        refused(call(bea, "PUT", "/api/settings/entries/sources.data-api?level=PROJECT", """{"value":""}""", project = "web"))
        refused(call(bea, "GET", "/api/integrations/health/data-api?level=ORG"))
        assertThat(settingsRows.findAllByKey(IntegrationKeys.DATA_API_TOKEN).filter { it.orgId == acme }).isEmpty()
    }

    @Test
    fun `the seed organization sees and writes the data API as before`() {
        val token = settingsRows.findAllByKey(IntegrationKeys.DATA_API_TOKEN).single { it.orgId == SeedTenancy.ORG_ID && it.projectId == null }
        val (value, encrypted) = token.value to token.encrypted
        try {
            assertThat(keys(call(cara, "GET", "/api/settings/view?page=ORG").json())).containsAll(dataApiKeys)

            val saved = call(cara, "PUT", "/api/settings/entries/DATA_API_TOKEN?level=ORG", """{"value":"seed-data-api-token"}""")

            assertThat(saved.statusCode()).describedAs(saved.body()).isEqualTo(200)
            assertThat(call(cara, "GET", "/api/integrations/health/data-api?level=ORG").statusCode()).isEqualTo(200)
            assertThat(
                call(cara, "GET", "/api/org")
                    .json()
                    .path("capabilities")
                    .path("integrations")
                    .map { it.asText() },
            ).contains("DATA_API")
        } finally {
            jdbc.update("UPDATE settings SET value = ?, encrypted = ? WHERE id = ?", value, encrypted, token.id)
        }
    }

    @Test
    fun `made available, Acme uses the data API - made unavailable, it is hidden again and its rows stay`() {
        val on = call(ada, "PUT", "/api/admin/organizations/$acme/integrations/DATA_API", """{"enabled":true}""")

        assertThat(on.statusCode()).describedAs(on.body()).isEqualTo(200)
        assertThat(on.json().path("available").asBoolean()).isTrue()
        assertThat(on.json().path("enabledBy").asText()).isEqualTo(ada)
        assertThat(on.json().path("enabledAt").isNull).isFalse()
        assertThat(keys(call(bea, "GET", "/api/settings/view?page=ORG").json())).containsAll(dataApiKeys)
        val saved = call(bea, "PUT", "/api/settings/entries/DATA_API_TOKEN?level=ORG", """{"value":"acme-data-api-token"}""")
        assertThat(saved.statusCode()).describedAs(saved.body()).isEqualTo(200)
        val detail = integrationsOf(acme)
        assertThat(detail.keys).containsExactlyElementsOf(Integration.entries.filter { it.restrictable }.map { it.name })
        assertThat(flags(detail.getValue("DATA_API"))).containsExactly(true, true, true)
        assertThat(detail.getValue("FIGMA").path("available").asBoolean()).describedAs("nobody restricts Figma").isTrue()
        val audit =
            jdbc.queryForMap(
                "SELECT module, org_id, details, target_entity, target_id FROM audit_logs WHERE username = ? AND action = 'set-organization-integration'",
                ada,
            )
        assertThat(audit["module"]).isEqualTo("platform")
        assertThat(audit["org_id"]).isNull()
        assertThat(audit["target_entity"] to audit["target_id"]).isEqualTo("organization" to acme.toString())
        assertThat(audit["details"] as String).contains("Data API allowed to Acme")

        val off = call(ada, "PUT", "/api/admin/organizations/$acme/integrations/data_api", """{"enabled":false}""")

        assertThat(off.statusCode()).describedAs(off.body()).isEqualTo(200)
        assertThat(off.json().path("available").asBoolean()).isFalse()
        assertThat(off.json().path("enabledBy").isNull).isTrue()
        assertThat(keys(call(bea, "GET", "/api/settings/view?page=ORG").json())).doesNotContainAnyElementsOf(dataApiKeys)
        refused(call(bea, "PUT", "/api/settings/entries/DATA_API_TOKEN?level=ORG", """{"value":"another"}"""))
        val row = settingsRows.findAllByKey(IntegrationKeys.DATA_API_TOKEN).single { it.orgId == acme }
        refused(call(bea, "PUT", "/api/settings/${row.id}", """{"value":"another"}"""))
        assertThat(settingsRows.findAllByKey(IntegrationKeys.DATA_API_TOKEN).filter { it.orgId == acme }).describedAs("its row stays").hasSize(1)
        assertThat(integrationsOf(acme).getValue("DATA_API").path("available").asBoolean()).isFalse()
    }

    /**
     * Allowed before the platform restricts it, an integration stays: restricting Confluence takes it from Globex, which has
     * settings of it and was not allowed it — the organization the catalog warned about — and leaves it to Acme.
     */
    @Test
    fun `an organization allowed an integration before it is restricted keeps it once it is, and the catalog names who would lose it`() {
        val restricted = PlatformSettingKeys.RESTRICTED_INTEGRATIONS
        val confluenceKeys = listOf(IntegrationKeys.CONFLUENCE_EMAIL, IntegrationKeys.CONFLUENCE_TOKEN, SourceSettingKeys.CONFLUENCE)
        val globex = fixture.globex.id!!
        settingsRows.save(
            SettingsEntry(key = IntegrationKeys.CONFLUENCE_EMAIL, value = "ops@acme.example", category = INTEGRATION_TOKEN, orgId = acme),
        )
        settingsRows.save(
            SettingsEntry(key = IntegrationKeys.CONFLUENCE_EMAIL, value = "ops@globex.example", category = INTEGRATION_TOKEN, orgId = globex),
        )

        val allowed = call(ada, "PUT", "/api/admin/organizations/$acme/integrations/CONFLUENCE", """{"enabled":true}""")

        assertThat(allowed.statusCode()).describedAs(allowed.body()).isEqualTo(200)
        assertThat(flags(allowed.json())).containsExactly(false, true, true)
        val warned = catalog().getValue("CONFLUENCE")
        assertThat(warned.path("restricted").asBoolean()).isFalse()
        val withSettings = warned.path("organizationsWithSettings").associate { it.path("id").asText() to it.path("enabled").asBoolean() }
        assertThat(withSettings).containsEntry(acme.toString(), true).containsEntry(globex.toString(), false)
        assertThat(catalog().getValue("JIRA").path("organizationsWithSettings").isEmpty).describedAs("never restricted").isTrue()
        try {
            val saved = call(ada, "PUT", "/api/admin/settings/entries/$restricted", """{"value":"[\"DATA_API\", \"confluence\"]"}""")
            assertThat(saved.statusCode()).describedAs(saved.body()).isEqualTo(200)

            assertThat(keys(call(bea, "GET", "/api/settings/view?page=ORG").json())).containsAll(confluenceKeys)
            assertThat(keys(call(dan, "GET", "/api/settings/view?page=ORG").json())).doesNotContainAnyElementsOf(confluenceKeys)
            assertThat(flags(integrationsOf(acme).getValue("CONFLUENCE"))).containsExactly(true, true, true)
            assertThat(flags(integrationsOf(globex).getValue("CONFLUENCE"))).containsExactly(true, false, false)
        } finally {
            call(ada, "PUT", "/api/admin/settings/entries/$restricted", """{"value":"[\"DATA_API\"]"}""")
        }
        assertThat(keys(call(dan, "GET", "/api/settings/view?page=ORG").json())).containsAll(confluenceKeys)
    }

    @Test
    fun `only a platform admin allows an integration, and only one the platform may restrict`() {
        val asManager = call(bea, "PUT", "/api/admin/organizations/$acme/integrations/DATA_API", """{"enabled":true}""")
        assertThat(asManager.statusCode()).isEqualTo(403)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM org_integrations WHERE org_id = ?", Long::class.java, acme)).isZero()

        for (enabled in listOf(true, false)) {
            val never = call(ada, "PUT", "/api/admin/organizations/$acme/integrations/JIRA", """{"enabled":$enabled}""")
            assertThat(never.statusCode()).describedAs(never.body()).isEqualTo(400)
            assertThat(never.json().path("message").asText()).isEqualTo("Jira is never restricted: every organization has it")
        }
        val ahead = call(ada, "PUT", "/api/admin/organizations/$acme/integrations/FIGMA", """{"enabled":true}""")
        assertThat(ahead.statusCode()).describedAs("allowed before the platform restricts it").isEqualTo(200)
        assertThat(flags(ahead.json())).containsExactly(false, true, true)
        assertThat(call(ada, "PUT", "/api/admin/organizations/$acme/integrations/SHAREPOINT", """{"enabled":true}""").statusCode()).isEqualTo(400)
        assertThat(call(ada, "PUT", "/api/admin/organizations/$acme/integrations/DATA_API", "{}").statusCode()).isEqualTo(400)
        assertThat(
            call(ada, "PUT", "/api/admin/organizations/${UUID.randomUUID()}/integrations/DATA_API", """{"enabled":true}""").statusCode(),
        ).isEqualTo(404)

        val catalog = call(ada, "GET", "/api/admin/integrations")
        assertThat(catalog.statusCode()).isEqualTo(200)
        val byId = catalog.json().associateBy { it.path("id").asText() }
        assertThat(byId.keys).containsExactlyElementsOf(Integration.entries.map { it.name })
        assertThat(byId.getValue("DATA_API").path("restricted").asBoolean()).isTrue()
        assertThat(byId.getValue("DATA_API").path("keys").map { it.asText() }).containsExactlyElementsOf(dataApiKeys)
        assertThat(byId.getValue("JIRA").path("restrictable").asBoolean()).isFalse()
        assertThat(call(bea, "GET", "/api/admin/integrations").statusCode()).isEqualTo(403)
    }

    private fun refused(response: HttpResponse<String>) {
        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(409)
        assertThat(response.json().path("code").asText()).isEqualTo(IntegrationNotAvailable.CODE)
        assertThat(response.json().path("message").asText()).startsWith("Data API is not available for this organization")
    }

    private fun keys(view: JsonNode): List<String> = view.path("entries").map { it.path("key").asText() }

    /** An integration on an organization's admin page: restricted, allowed to it, available to it. */
    private fun flags(integration: JsonNode): List<Boolean> = listOf("restricted", "enabled", "available").map { integration.path(it).asBoolean() }

    /** Organization [orgId]'s integrations on its admin page, by name. */
    private fun integrationsOf(orgId: UUID): Map<String, JsonNode> =
        call(ada, "GET", "/api/admin/organizations/$orgId").json().path("integrations").associateBy { it.path("id").asText() }

    /** The catalog of integrations, by name. */
    private fun catalog(): Map<String, JsonNode> = call(ada, "GET", "/api/admin/integrations").json().associateBy { it.path("id").asText() }

    private fun user(
        email: String,
        vararg onAccount: String,
    ): User {
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        return users.save(User(email = email, firstName = "Integ", lastName = "Avail", authProvider = AuthProvider.GOOGLE, roles = held))
    }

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
