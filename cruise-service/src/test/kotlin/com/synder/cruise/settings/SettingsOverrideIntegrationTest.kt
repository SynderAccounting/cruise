package com.synder.cruise.settings

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ObjectNode
import com.sun.net.httpserver.HttpServer
import com.synder.cruise.audit.repository.AuditLogRepository
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.service.GitHubMemberCatalog
import com.synder.cruise.delivery.service.JiraLabelCatalog
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.integration.OutboundAddressPolicy
import com.synder.cruise.integration.github.PortalTokenPlaces
import com.synder.cruise.integration.jira.JiraClient
import com.synder.cruise.security.accessTokenOf
import com.synder.cruise.security.domain.AuthProvider
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.domain.User
import com.synder.cruise.security.jwt.JwtTokenProvider
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.dto.MASKED_VALUE
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenancyMembers
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrgMemberRepository
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CopyOnWriteArrayList
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.data.domain.PageRequest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles

/**
 * Connections per project over HTTP: Acme's manager sets its connections, a project
 * overrides them through the settings pages' API, and each project reads its own. Acme (slug `acme-settings-override`)
 * has web and api, Globex web. Bea manages Acme; Dana develops in web; Ada is a platform admin in Acme who manages nothing.
 *
 * The application context is WebSocketTenancyIntegrationTest's — a real port — so no new one starts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["spring.quartz.auto-startup=false"],
)
@ActiveProfiles("test")
@Tag("integration")
class SettingsOverrideIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var places: PortalTokenPlaces

    @Autowired lateinit var tokens: JwtTokenProvider

    @Autowired lateinit var users: UserRepository

    @Autowired lateinit var roles: RoleRepository

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var members: OrgMemberRepository

    @Autowired lateinit var projectMembers: ProjectMemberRepository

    @Autowired lateinit var audit: AuditLogRepository

    @Autowired lateinit var settings: SettingsRepository

    @Autowired lateinit var credentials: CredentialResolver

    @Autowired lateinit var resolver: DeliverySettingsResolver

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var jira: JiraClient

    @Autowired lateinit var labels: JiraLabelCatalog

    @Autowired lateinit var people: GitHubMemberCatalog

    @Autowired lateinit var addresses: OutboundAddressPolicy

    private val boss = "override-boss@acme.example"
    private val dev = "override-dev@acme.example"
    private val admin = "override-admin@acme.example"

    private lateinit var fixture: TenancyFixture
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }

    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "settings-override")
        val join = TenancyMembers(members, projectMembers, roles)
        join.join(user(boss), fixture.acme.id!!, manager = true)
        join.join(user(dev), fixture.acme.id!!, projects = mapOf(fixture.acmeWeb.projectId!! to setOf(Roles.DEVELOPER)))
        join.join(user(admin, Roles.ADMIN), fixture.acme.id!!)
    }

    @AfterEach
    fun tearDown() {
        // The audit rows these requests wrote name Acme: deleting Acme would leave them with no organization.
        jdbc.update("DELETE FROM audit_logs WHERE org_id IN (?, ?)", fixture.acme.id, fixture.globex.id)
        // And the admin panel's are the platform's own: no organization from the start.
        jdbc.update("DELETE FROM audit_logs WHERE username IN (?, ?, ?)", boss, dev, admin)
        listOf(boss, dev, admin).forEach { users.findByEmail(it)?.let(users::delete) }
        fixture.close()
    }

    @Test
    fun `a project overrides its organization's GitHub token, and a reset gives it the organization's back`() {
        assertThat(call(boss, "PUT", "/api/settings/entries/GITHUB_TOKEN?level=ORG", """{"value":"acme-token"}""").statusCode()).isEqualTo(200)
        // What a client says about the row's category and encryption is not read: a row is made as the catalog says.
        val override =
            call(
                boss,
                "PUT",
                "/api/settings/entries/GITHUB_TOKEN?level=PROJECT",
                """{"value":"web-token","category":"SYSTEM_SETTING","encrypted":false}""",
                "web",
            )

        assertThat(override.statusCode()).isEqualTo(200)
        override.json().let {
            assertThat(it.path("level").asText()).isEqualTo("PROJECT")
            assertThat(it.path("category").asText()).isEqualTo("INTEGRATION_TOKEN")
            assertThat(it.path("encrypted").asBoolean()).isTrue()
            assertThat(it.path("value").asText()).isEqualTo(MASKED_VALUE)
        }
        val row = settings.findAllByKey(IntegrationKeys.GITHUB_TOKEN).single { it.projectId == fixture.acmeWeb.projectId }
        assertThat(row.category).isEqualTo(SettingsCategory.INTEGRATION_TOKEN)
        assertThat(row.encrypted).isTrue()
        assertThat(row.value).isNotEqualTo("web-token")
        assertThat(TenantContext.run(fixture.acmeWeb) { credentials.resolve(IntegrationKeys.GITHUB_TOKEN) }).isEqualTo("web-token")
        assertThat(TenantContext.run(fixture.acmeApi) { credentials.resolve(IntegrationKeys.GITHUB_TOKEN) }).isEqualTo("acme-token")
        // A refusal of the portal's token names the token in force: the project's own for web, Acme's for api.
        assertThat(TenantContext.run(fixture.acmeWeb) { places.current()?.source }).isEqualTo("saved in project Web's settings")
        assertThat(TenantContext.run(fixture.acmeApi) { places.current()?.source }).isEqualTo("saved in Acme's Organization settings")

        val page = call(boss, "GET", "/api/settings/view?page=PROJECT", project = "web").json()
        page.path("entries").single { it.path("key").asText() == IntegrationKeys.GITHUB_TOKEN }.let {
            assertThat(it.path("source").asText()).isEqualTo("PROJECT")
            assertThat(it.path("value").asText()).isEqualTo(MASKED_VALUE)
            assertThat(it.path("inherited").path("hasValue").asBoolean()).isTrue()
            assertThat(it.path("section").asText()).isEqualTo("github")
        }
        assertThat(page.path("project").path("key").asText()).isEqualTo("web")
        assertThat(page.path("organization").path("name").asText()).isEqualTo("Acme")

        assertThat(call(boss, "DELETE", "/api/settings/entries/GITHUB_TOKEN?level=PROJECT", project = "web").statusCode()).isEqualTo(204)
        assertThat(TenantContext.run(fixture.acmeWeb) { credentials.resolve(IntegrationKeys.GITHUB_TOKEN) }).isEqualTo("acme-token")
        assertThat(call(boss, "DELETE", "/api/settings/entries/GITHUB_TOKEN?level=PROJECT", project = "web").statusCode()).isEqualTo(404)

        val written = audit.findFiltered(boss, "settings", null, fixture.acme.id, PageRequest.of(0, 10)).content
        assertThat(written.map { it.action }).contains("set-setting", "override-setting", "reset-setting")
        assertThat(written.map { it.details.orEmpty() }).noneMatch { it.contains("acme-token") || it.contains("web-token") }
    }

    /**
     * Defaults for projects: Acme's manager sets a project's setting for its projects, each of which then reads it; web sets
     * its own, which wins there and is listed under the default, and a reset gives web Acme's back; removing the default
     * gives api the default in the code. Each write is audited.
     */
    @Test
    fun `a project setting the organization sets is what its projects follow, until one sets its own and resets it`() {
        val key = DeliverySettingKeys.MAX_TURNS_PER_PHASE

        fun readIn(project: Tenant) = TenantContext.run(project) { resolver.getInt(key, 100) }

        val set = call(boss, "PUT", "/api/settings/entries/$key?level=ORG", """{"value":"250"}""", "web")
        assertThat(set.statusCode()).describedAs(set.body()).isEqualTo(200)
        assertThat(set.json().path("level").asText()).isEqualTo("ORG")
        assertThat(readIn(fixture.acmeWeb) to readIn(fixture.acmeApi)).isEqualTo(250 to 250)
        // Another organization's project never reads Acme's default: the built-in value, then Globex's own default.
        assertThat(readIn(fixture.globexWeb)).isEqualTo(100)
        settings.save(
            SettingsEntry(key = key, value = "150", category = SettingsCategory.DELIVERY_SETTING, orgId = fixture.globex.id),
        )
        resolver.evict()
        assertThat(readIn(fixture.globexWeb) to readIn(fixture.acmeWeb)).isEqualTo(150 to 250)
        organizationPage().let { page ->
            assertThat(
                page
                    .path("projectDefaults")
                    .single { it.path("key").asText() == key }
                    .path("source")
                    .asText(),
            ).isEqualTo("ORG")
            assertThat(page.path("unknown").map { it.path("key").asText() }).doesNotContain(key)
        }

        assertThat(call(boss, "PUT", "/api/settings/entries/$key?level=PROJECT", """{"value":"300"}""", "web").statusCode()).isEqualTo(200)
        assertThat(readIn(fixture.acmeWeb) to readIn(fixture.acmeApi)).isEqualTo(300 to 250)
        call(boss, "GET", "/api/settings/view?page=PROJECT", project = "web").json().path("entries").single { it.path("key").asText() == key }.let {
            assertThat(it.path("source").asText()).isEqualTo("PROJECT")
            assertThat(it.path("inherited").path("value").asText()).isEqualTo("250")
        }
        assertThat(
            organizationPage()
                .path("projectDefaults")
                .single { it.path("key").asText() == key }
                .path("overriddenIn")
                .map { it.path("key").asText() },
        ).containsExactly("web")

        assertThat(call(boss, "DELETE", "/api/settings/entries/$key?level=PROJECT", project = "web").statusCode()).isEqualTo(204)
        assertThat(readIn(fixture.acmeWeb)).isEqualTo(250)
        assertThat(settings.findAllByKey(key).filter { it.orgId == fixture.acme.id }.map { it.projectId }).containsExactly(null)
        assertThat(call(boss, "DELETE", "/api/settings/entries/$key?level=PROJECT", project = "web").statusCode()).isEqualTo(404)

        assertThat(call(boss, "DELETE", "/api/settings/entries/$key?level=ORG", project = "web").statusCode()).isEqualTo(204)
        assertThat(readIn(fixture.acmeApi)).isEqualTo(100)
        assertThat(settings.findAllByKey(key).filter { it.orgId == fixture.acme.id }).isEmpty()
        assertThat(call(boss, "DELETE", "/api/settings/entries/$key?level=ORG", project = "web").statusCode()).isEqualTo(404)
        // With no default of Acme's, there is nothing to reset to.
        assertThat(call(boss, "PUT", "/api/settings/entries/$key?level=PROJECT", """{"value":"300"}""", "web").statusCode()).isEqualTo(200)
        assertThat(call(boss, "DELETE", "/api/settings/entries/$key?level=PROJECT", project = "web").statusCode()).isEqualTo(400)

        val written = audit.findFiltered(boss, "settings", null, fixture.acme.id, PageRequest.of(0, 20)).content.map { it.action }
        assertThat(written).contains("set-setting", "reset-setting", "remove-project-default")
    }

    /**
     * What an organization may not set for its projects: a server's setting, a QA one, one a project owns — and no setting
     * saved empty there, which its projects would read as the default in the code. Only its manager sets or removes one.
     */
    @Test
    fun `an organization sets no server's, QA's or project's own setting for its projects, and only its manager sets one`() {
        val refused =
            mapOf(
                DeliverySettingKeys.MAX_CONCURRENT_SESSIONS to "4",
                DeliverySettingKeys.JIRA_PROJECT_KEY to "SD",
                DeliverySettingKeys.TARGET_REPOS to """["web"]""",
                DeliverySettingKeys.MAX_TURNS_PER_PHASE to "",
                // Every project is given its own row of these as it is made: an organization's value would never apply.
                DeliverySettingKeys.JIRA_SYNC_ENABLED to "true",
                SourceSettingKeys.PHASES to """{"read":"all","waitSeconds":300}""",
                // An agent serves one project: the organization's default names none.
                DeliverySettingKeys.IMPLEMENT_EXECUTOR to "external:web-agent",
                DeliverySettingKeys.ANALYST_EXECUTOR to "external:web-agent",
            )
        for ((key, value) in refused) {
            val response = call(boss, "PUT", "/api/settings/entries/$key?level=ORG", json.writeValueAsString(mapOf("value" to value)), "web")
            assertThat(response.statusCode()).describedAs("$key: ${response.body()}").isEqualTo(400)
        }
        // Acme has no QA: a QA setting is refused before its level is looked at.
        val qa = call(boss, "PUT", "/api/settings/entries/${DeliverySettingKeys.QA_HANDOVER_ENABLED}?level=ORG", """{"value":"true"}""", "web")
        assertThat(qa.statusCode()).describedAs(qa.body()).isIn(400, 409)
        assertThat(
            call(dev, "PUT", "/api/settings/entries/delivery.base-branch?level=ORG", """{"value":"main"}""", "web").statusCode(),
        ).isEqualTo(403)
        assertThat(call(dev, "DELETE", "/api/settings/entries/delivery.base-branch?level=ORG", project = "web").statusCode()).isEqualTo(403)
        assertThat(call(dev, "DELETE", "/api/settings/entries/delivery.base-branch?level=PROJECT", project = "web").statusCode()).isEqualTo(403)
        assertThat(call(boss, "DELETE", "/api/settings/entries/delivery.base-branch?level=PLATFORM", project = "web").statusCode()).isEqualTo(400)
        assertThat(
            (refused.keys + DeliverySettingKeys.QA_HANDOVER_ENABLED).flatMap { settings.findAllByKey(it) }.filter { it.orgId == fixture.acme.id },
        ).isEmpty()
    }

    /**
     * A project's own value saved empty would read as the built-in one, not its organization's default: refused once Acme
     * holds a default, as for an organization's key — before, it may be saved as it always could.
     */
    @Test
    fun `a project's own value of a setting its organization holds a default of is not saved empty`() {
        val key = DeliverySettingKeys.BASE_BRANCH
        val empty = """{"value":""}"""
        assertThat(call(boss, "PUT", "/api/settings/entries/$key?level=PROJECT", empty, "web").statusCode()).isEqualTo(200)
        assertThat(call(boss, "PUT", "/api/settings/entries/$key?level=ORG", """{"value":"develop"}""", "web").statusCode()).isEqualTo(200)

        val refused = call(boss, "PUT", "/api/settings/entries/$key?level=PROJECT", empty, "api")

        assertThat(refused.statusCode()).isEqualTo(400)
        assertThat(refused.json().path("message").asText()).isEqualTo("Reset to organization instead of saving it empty")
        assertThat(call(boss, "PUT", "/api/settings/entries/$key?level=PROJECT", """{"value":"main"}""", "api").statusCode()).isEqualTo(200)
    }

    /**
     * An executor's default for an organization's projects is local or external: an agent serves one project. A named agent
     * is refused with a 400 that says so — on the pages and in the new-organization template alike.
     */
    @Test
    fun `an organization's default executor is local or external, never an agent`() {
        for (key in listOf(DeliverySettingKeys.IMPLEMENT_EXECUTOR, DeliverySettingKeys.ANALYST_EXECUTOR)) {
            val named = call(boss, "PUT", "/api/settings/entries/$key?level=ORG", """{"value":"external:web-agent"}""", "web")
            assertThat(named.statusCode()).describedAs(named.body()).isEqualTo(400)
            assertThat(named.json().path("message").asText()).contains("$key for every project of the organization is local or external")
            for (value in listOf("local", "external")) {
                val response = call(boss, "PUT", "/api/settings/entries/$key?level=ORG", json.writeValueAsString(mapOf("value" to value)), "web")
                assertThat(response.statusCode()).describedAs("$key=$value: ${response.body()}").isEqualTo(200)
            }
        }

        val template = PlatformSettingKeys.NEW_ORGANIZATION_SETTINGS
        val row = settings.findAllByKey(template).single()
        val withAgent = (json.readTree(row.value) as ObjectNode).put(DeliverySettingKeys.IMPLEMENT_EXECUTOR, "external:web-agent")
        val refused = call(admin, "PUT", "/api/admin/settings/entries/$template", json.writeValueAsString(mapOf("value" to withAgent.toString())))
        assertThat(refused.statusCode()).isEqualTo(400)
        assertThat(refused.json().path("message").asText()).contains("is local or external")
        assertThat(settings.findAllByKey(template).single().value).isEqualTo(row.value)
    }

    private fun organizationPage(): JsonNode = call(boss, "GET", "/api/settings/view?page=ORG", project = "web").json()

    /**
     * web has a Jira and a GitHub token of its own, api follows Acme's. In each project the Jira client, the
     * credentials and the GitHub calls use that project's, and what one project read — Jira's labels, GitHub's people — is
     * never the other's: both read the same GitHub organization, so only a cache kept per project tells their people apart.
     * A stub server stands in for both: a path per Jira, and one GitHub that answers by token.
     */
    @Test
    fun `a project with its own Jira and GitHub reads its own, its sibling the organization's`() {
        // The stub is a local http server: Acme reaches it only while the outbound address policy is told so.
        val local = addresses.exempt
        addresses.exempt = { it == fixture.acme.id }
        try {
            readsItsOwn()
        } finally {
            addresses.exempt = local
        }
    }

    private fun readsItsOwn() {
        Stub().use { stub ->
            set(IntegrationKeys.JIRA_URL, "${stub.base}/acme-jira")
            set(IntegrationKeys.JIRA_EMAIL, "bot@acme.example")
            set(IntegrationKeys.JIRA_TOKEN, "acme-jira-token")
            set(SourceSettingKeys.JIRA, ExampleSources.values.getValue(SourceSettingKeys.JIRA))
            set(IntegrationKeys.GITHUB_TOKEN, "acme-github-token")
            set(DeliverySettingKeys.GITHUB_ORG, "acme")
            set(
                SourceSettingKeys.GIT,
                ExampleSources.values
                    .getValue(SourceSettingKeys.GIT)
                    .replace("\"apiUrl\":\"https://api.github.com\"", "\"apiUrl\":\"${stub.base}/github\"")
                    .replace("\"attempts\":3", "\"attempts\":1"),
            )
            set(IntegrationKeys.JIRA_URL, "${stub.base}/web-jira", project = "web")
            set(IntegrationKeys.JIRA_EMAIL, "bot@web.example", project = "web")
            set(IntegrationKeys.JIRA_TOKEN, "web-jira-token", project = "web")
            set(IntegrationKeys.GITHUB_TOKEN, "web-github-token", project = "web")
            // web's own repositories, whose collaborators the picker reads too: no project has any by default.
            set(DeliverySettingKeys.TARGET_REPOS, """["storefront"]""", project = "web")

            assertThat(TenantContext.run(fixture.acmeWeb) { jira.baseUrl() }).isEqualTo("${stub.base}/web-jira")
            assertThat(TenantContext.run(fixture.acmeApi) { jira.baseUrl() }).isEqualTo("${stub.base}/acme-jira")
            assertThat(TenantContext.run(fixture.acmeWeb) { labels.search(null, 0, 10).items }).containsExactly("web-label")
            assertThat(TenantContext.run(fixture.acmeApi) { labels.search(null, 0, 10).items }).containsExactly("acme-label")
            val beforeWeb = stub.seen.size
            assertThat(TenantContext.run(fixture.acmeWeb) { people.members().members.map { it.login } }).containsExactly("web-person")
            val webCalls = stub.seen.drop(beforeWeb)
            assertThat(TenantContext.run(fixture.acmeApi) { people.members().members.map { it.login } }).containsExactly("acme-person")

            assertThat(stub.seen).contains(
                "/web-jira/rest/api/3/label" to basic("bot@web.example", "web-jira-token"),
                "/acme-jira/rest/api/3/label" to basic("bot@acme.example", "acme-jira-token"),
                "/github/orgs/acme/members" to "Bearer web-github-token",
                "/github/orgs/acme/members" to "Bearer acme-github-token",
            )
            assertThat(webCalls.map { it.first }).contains("/github/orgs/acme/members").anyMatch { it.startsWith("/github/repos/acme/") }
            assertThat(webCalls.map { it.second }.toSet()).containsExactly("Bearer web-github-token")

            assertThat(call(boss, "DELETE", "/api/settings/entries/JIRA_URL?level=PROJECT", project = "web").statusCode()).isEqualTo(204)
            assertThat(TenantContext.run(fixture.acmeWeb) { jira.baseUrl() }).isEqualTo("${stub.base}/acme-jira")
        }
    }

    @Test
    fun `a key or a level the pages do not place is a 400`() {
        assertThat(call(boss, "PUT", "/api/settings/entries/x.unknown?level=PROJECT", """{"value":"1"}""", "web").statusCode()).isEqualTo(400)
        assertThat(call(boss, "PUT", "/api/settings/entries/SLACK_TOKEN?level=PROJECT", """{"value":"1"}""", "web").statusCode()).isEqualTo(400)
        assertThat(call(boss, "DELETE", "/api/settings/entries/delivery.base-branch?level=PROJECT", project = "web").statusCode()).isEqualTo(400)
        assertThat(call(boss, "DELETE", "/api/settings/entries/GITHUB_TOKEN?level=ORG", project = "web").statusCode()).isEqualTo(400)
        assertThat(call(boss, "GET", "/api/settings/view?page=SERVER", project = "web").statusCode()).isEqualTo(400)
        // A key with dots is one path segment.
        assertThat(
            call(boss, "PUT", "/api/settings/entries/delivery.github-org?level=ORG", """{"value":"acme"}""", "web").statusCode(),
        ).isEqualTo(200)
    }

    @Test
    fun `the organization's pages are its manager's, the server's the platform admin panel's`() {
        assertThat(call(dev, "PUT", "/api/settings/entries/GITHUB_TOKEN?level=PROJECT", """{"value":"t"}""", "web").statusCode()).isEqualTo(403)
        assertThat(call(dev, "GET", "/api/settings/view?page=PROJECT", project = "web").statusCode()).isEqualTo(403)
        assertThat(call(admin, "GET", "/api/settings/view?page=PROJECT").statusCode()).isEqualTo(403)
        assertThat(call(admin, "PUT", "/api/settings/entries/GITHUB_TOKEN?level=ORG", """{"value":"t"}""").statusCode()).isEqualTo(403)
        // The server's page is the platform admin panel's — refused on the settings API to everyone.
        assertThat(call(boss, "GET", "/api/settings/view?page=PLATFORM", project = "web").statusCode()).isEqualTo(400)
        assertThat(call(admin, "GET", "/api/settings/view?page=PLATFORM").statusCode()).isEqualTo(403)
        assertThat(call(boss, "GET", "/api/admin/settings", project = "web").statusCode()).isEqualTo(403)

        val server = call(admin, "GET", "/api/admin/settings")
        assertThat(server.statusCode()).isEqualTo(200)
        assertThat(server.json().path("entries").size()).isEqualTo(62)
    }

    /**
     * The company domains pass their validator when a platform admin saves them: a wildcard, a bare domain that
     * is no JSON array, an address — each a 400 that names the setting, and the list keeps the value it had.
     */
    @Test
    fun `the company domains refuse anything but a list of domains, and keep the value they had`() {
        val key = PlatformSettingKeys.COMPANY_DOMAINS
        val before = settings.findAllByKey(key).single().value

        for (value in listOf("""["*"]""", "acme.example", """["a@acme.example"]""")) {
            val refused = call(admin, "PUT", "/api/admin/settings/entries/$key", json.writeValueAsString(mapOf("value" to value)))

            assertThat(refused.statusCode()).describedAs(value).isEqualTo(400)
            assertThat(refused.json().path("message").asText()).describedAs(value).startsWith(key)
        }
        assertThat(settings.findAllByKey(key).single().value).isEqualTo(before)
    }

    /**
     * The new-organization template passes its check when a platform admin saves it: one without the
     * GitHub connector, which a new organization cannot do without, is a 400 naming it, and the template keeps its value.
     */
    @Test
    fun `a new-organization template without sources git is refused on save, and keeps the value it had`() {
        val key = PlatformSettingKeys.NEW_ORGANIZATION_SETTINGS
        val row = settings.findAllByKey(key).single()
        val noGit = (json.readTree(row.value) as ObjectNode).apply { remove("sources.git") }

        val refused = call(admin, "PUT", "/api/admin/settings/entries/$key", json.writeValueAsString(mapOf("value" to noGit.toString())))

        assertThat(refused.statusCode()).isEqualTo(400)
        assertThat(refused.json().path("message").asText()).startsWith(key).contains("sources.git is missing")
        // The settings API finds no server row.
        assertThat(call(boss, "PUT", "/api/settings/${row.id}", """{"value":"{}"}""", "web").statusCode()).isEqualTo(404)
        assertThat(settings.findAllByKey(key).single().value).isEqualTo(row.value)
    }

    /** Sets [key] for Acme, or for one of its projects ([project]) — Override — through the pages' API, as Bea. */
    private fun set(
        key: String,
        value: String,
        project: String? = null,
    ) {
        val level = if (project == null) "ORG" else "PROJECT"
        val response = call(boss, "PUT", "/api/settings/entries/$key?level=$level", json.writeValueAsString(mapOf("value" to value)), project)
        assertThat(response.statusCode()).describedAs("$key on $level: ${response.body()}").isEqualTo(200)
    }

    private fun basic(
        email: String,
        token: String,
    ) = "Basic " +
        java.util.Base64
            .getEncoder()
            .encodeToString("$email:$token".toByteArray())

    /** Jira and GitHub on one local port: what each request asked, and as whom. */
    private class Stub : AutoCloseable {
        val seen = CopyOnWriteArrayList<Pair<String, String?>>()

        private val server =
            HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
                createContext("/") { exchange ->
                    seen += exchange.requestURI.path to exchange.requestHeaders.getFirst("Authorization")
                    val body =
                        when (exchange.requestURI.path) {
                            "/acme-jira/rest/api/3/label" -> """{"values":["acme-label"],"isLast":true}"""
                            "/web-jira/rest/api/3/label" -> """{"values":["web-label"],"isLast":true}"""
                            "/github/orgs/acme/members" ->
                                if (exchange.requestHeaders.getFirst("Authorization") == "Bearer web-github-token") {
                                    """[{"login":"web-person","id":2}]"""
                                } else {
                                    """[{"login":"acme-person","id":1}]"""
                                }
                            else -> "[]"
                        }.toByteArray()
                    exchange.responseHeaders.add("Content-Type", "application/json")
                    exchange.sendResponseHeaders(200, body.size.toLong())
                    exchange.responseBody.use { it.write(body) }
                }
                start()
            }

        val base = "http://127.0.0.1:${server.address.port}"

        override fun close() = server.stop(0)
    }

    private fun user(
        email: String,
        vararg onAccount: String,
    ): User {
        val held = (listOf(Roles.USER) + onAccount).map { requireNotNull(roles.findByName(it)) }.toMutableSet()
        return users.save(User(email = email, firstName = "Test", lastName = "Person", authProvider = AuthProvider.GOOGLE, roles = held))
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
