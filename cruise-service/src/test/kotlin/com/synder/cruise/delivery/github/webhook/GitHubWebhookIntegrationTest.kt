package com.synder.cruise.delivery.github.webhook

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.github.service.GitHubIssueIntakeService
import com.synder.cruise.delivery.github.webhook.domain.GitHubAppInstallation
import com.synder.cruise.delivery.github.webhook.repository.GitHubAppInstallationRepository
import com.synder.cruise.delivery.github.webhook.service.GitHubWebhooksService
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.Mockito.after
import org.mockito.Mockito.never
import org.mockito.Mockito.timeout
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.core.env.Environment
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean

/**
 * The GitHub App's webhook over HTTP (ACME-1460), against the database: with no secret the portal takes nothing; a signed
 * `issues` delivery of Acme's installation about Acme web's repository runs the project's GitHub pass (the intake stubbed)
 * when the project takes that repository's issues by webhook, and only then — never Globex's project, which names the same
 * repository; a delivery of Globex's installation runs Globex's alone, one of an installation no organization connected
 * none, and GitHub's word that an installation was deleted disconnects it. A redelivery is taken once, a burst makes one
 * pass, a bad signature none; a project's settings see the latest delivery of its organization's installations alone.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class GitHubWebhookIntegrationTest {
    @Autowired lateinit var environment: Environment

    @Autowired lateinit var settingsService: SettingsService

    @Autowired lateinit var settingsRows: SettingsRepository

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var gitHubWebhooksService: GitHubWebhooksService

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var dataSource: DataSource

    @Autowired lateinit var installations: GitHubAppInstallationRepository

    @MockitoBean lateinit var gitHubIssueIntakeService: GitHubIssueIntakeService

    private val secret = "webhook-secret-of-the-integration-test"
    private val http = HttpClient.newHttpClient()
    private val json = ObjectMapper()
    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val base get() = "http://localhost:${environment.getRequiredProperty("local.server.port")}"
    private val owner = "acme-gh-${UUID.randomUUID().toString().take(6)}"
    private val acmeInstallation = ThreadLocalRandom.current().nextLong(1_000_000_000L, 2_000_000_000L)
    private val globexInstallation = acmeInstallation + 1
    private lateinit var fixture: TenancyFixture

    /** The projects whose pass ran, in order. */
    private val ran: MutableList<UUID?> = Collections.synchronizedList(mutableListOf())

    @BeforeEach
    fun setUp() {
        `when`(gitHubIssueIntakeService.webhookPass()).thenAnswer {
            ran += TenantContext.get()?.projectId
            true
        }
        fixture = TenancyFixture(organizations, projects, "github-webhook-${UUID.randomUUID().toString().take(6)}")
        setting(fixture.acmeWeb, DeliverySettingKeys.GITHUB_ORG, owner)
        setting(fixture.acmeWeb, DeliverySettingKeys.TARGET_REPOS, """["web-app"]""")
        setting(fixture.acmeWeb, DeliverySettingKeys.GITHUB_INTAKE_ENABLED, "true")
        setting(fixture.acmeWeb, DeliverySettingKeys.GITHUB_INTAKE_WEBHOOKS, "true")
        // Acme's API project takes the same repository's issues, but by polling alone.
        setting(fixture.acmeApi, DeliverySettingKeys.GITHUB_ORG, owner)
        setting(fixture.acmeApi, DeliverySettingKeys.TARGET_REPOS, """["web-app"]""")
        setting(fixture.acmeApi, DeliverySettingKeys.GITHUB_INTAKE_ENABLED, "true")
        // Globex's web project names the very same repository, by webhook too: only an installation of Globex's reaches it.
        setting(fixture.globexWeb, DeliverySettingKeys.GITHUB_ORG, owner)
        setting(fixture.globexWeb, DeliverySettingKeys.TARGET_REPOS, """["web-app"]""")
        setting(fixture.globexWeb, DeliverySettingKeys.GITHUB_INTAKE_ENABLED, "true")
        setting(fixture.globexWeb, DeliverySettingKeys.GITHUB_INTAKE_WEBHOOKS, "true")
        installations.save(GitHubAppInstallation(installationId = acmeInstallation, orgId = fixture.acmeWeb.orgId, accountLogin = owner))
    }

    @AfterEach
    fun tearDown() {
        settingsRows.deleteAll(settingsRows.findAllByKey(PlatformSettingKeys.GITHUB_APP_WEBHOOK_SECRET))
        jdbc.update("DELETE FROM github_webhook_deliveries WHERE delivery_id LIKE 'it-%'")
        jdbc.update("DELETE FROM github_app_installations WHERE installation_id IN (?, ?)", acmeInstallation, globexInstallation)
        fixture.close()
        settings.evict()
    }

    private fun setting(
        tenant: Tenant,
        key: String,
        value: String,
    ) {
        jdbc.update(
            "INSERT INTO settings (key, value, category, encrypted, org_id, project_id) VALUES (?, ?, 'DELIVERY_SETTING', false, ?, ?)",
            key,
            value,
            tenant.orgId,
            tenant.projectId,
        )
        settings.evict()
    }

    /** The platform's secret, set as the platform admin sets it. */
    private fun setSecret() {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("webhook-test-admin@platform.example", null, listOf(SimpleGrantedAuthority("ROLE_ADMIN")))
        try {
            TenantContext.runAsNobody { settingsService.putPlatform(PlatformSettingKeys.GITHUB_APP_WEBHOOK_SECRET, SettingEntryRequest(secret)) }
        } finally {
            SecurityContextHolder.clearContext()
        }
        settings.evict()
    }

    private fun issueEvent(
        action: String = "opened",
        repository: String = "$owner/web-app",
        installation: Long = acmeInstallation,
    ): String =
        """{"action":"$action","issue":{"number":7,"title":"Round totals"},"repository":{"full_name":"$repository"},""" +
            """"installation":{"id":$installation}}"""

    private fun deliver(
        body: String,
        delivery: String = "it-${UUID.randomUUID()}",
        event: String = "issues",
        signature: String? = GitHubWebhookSignature.sign(secret, body.toByteArray()),
    ): HttpResponse<String> {
        val request =
            HttpRequest
                .newBuilder(URI.create("$base/api/github/webhook"))
                .header("Content-Type", "application/json")
                .header("X-GitHub-Event", event)
                .header("X-GitHub-Delivery", delivery)
                .apply { if (signature != null) header("X-Hub-Signature-256", signature) }
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build()
        return http.send(request, HttpResponse.BodyHandlers.ofString())
    }

    private fun rows(delivery: String): Int =
        jdbc.queryForObject("SELECT count(*) FROM github_webhook_deliveries WHERE delivery_id = ?", Int::class.java, delivery)!!

    @Test
    fun `with no secret set the portal takes no delivery`() {
        val delivery = "it-${UUID.randomUUID()}"

        val response = deliver(issueEvent(), delivery = delivery)

        assertThat(response.statusCode()).describedAs(response.body()).isEqualTo(404)
        assertThat(rows(delivery)).isZero()
        verify(gitHubIssueIntakeService, after(500).never()).webhookPass()
    }

    @Test
    fun `a signed issue event runs the GitHub pass of the project that takes it by webhook, and is taken once`() {
        setSecret()
        val delivery = "it-${UUID.randomUUID()}"

        val first = deliver(issueEvent(), delivery = delivery)

        assertThat(first.statusCode()).describedAs(first.body()).isEqualTo(202)
        assertThat(json.readTree(first.body()).path("projects").asInt())
            .describedAs("Acme web takes it by webhook, Acme API by polling, Globex web is another organization's")
            .isEqualTo(1)
        verify(gitHubIssueIntakeService, timeout(10_000).times(1)).webhookPass()
        assertThat(ran).containsExactly(fixture.acmeWeb.projectId)
        assertThat(rows(delivery)).isEqualTo(1)

        val again = deliver(issueEvent(), delivery = delivery)

        assertThat(again.statusCode()).isEqualTo(200)
        assertThat(json.readTree(again.body()).path("status").asText()).isEqualTo("duplicate")
        verify(gitHubIssueIntakeService, after(4_000).times(1)).webhookPass()

        val status = TenantContext.run(fixture.acmeWeb) { gitHubWebhooksService.statusForProject() }
        assertThat(status.configured).isTrue()
        assertThat(status.lastEvent?.repository).isEqualTo("$owner/web-app")
        assertThat(status.lastEvent?.action).isEqualTo("opened")
        assertThat(status.connected).isTrue()
        // Globex connected nothing: its settings see nothing of Acme's installation.
        val globex = TenantContext.run(fixture.globexWeb) { gitHubWebhooksService.statusForProject() }
        assertThat(globex.connected).isFalse()
        assertThat(globex.lastEvent).isNull()
        assertThat(globex.lastReceivedAt).isNull()
    }

    @Test
    fun `an event of another organization's installation runs that organization's projects alone, of no connected one none`() {
        setSecret()
        installations.save(GitHubAppInstallation(installationId = globexInstallation, orgId = fixture.globexWeb.orgId, accountLogin = owner))

        val globex = deliver(issueEvent(installation = globexInstallation))
        val nobody = deliver(issueEvent(installation = globexInstallation + 1))

        assertThat(json.readTree(globex.body()).path("projects").asInt()).isEqualTo(1)
        assertThat(json.readTree(nobody.body()).path("projects").asInt()).isZero()
        verify(gitHubIssueIntakeService, timeout(10_000).times(1)).webhookPass()
        verify(gitHubIssueIntakeService, after(4_000).times(1)).webhookPass()
        assertThat(ran).containsExactly(fixture.globexWeb.projectId)
    }

    @Test
    fun `GitHub's word that an installation was deleted disconnects it`() {
        setSecret()

        val deleted = deliver("""{"action":"deleted","installation":{"id":$acmeInstallation}}""", event = "installation")

        assertThat(deleted.statusCode()).isEqualTo(202)
        assertThat(installations.findByInstallationId(acmeInstallation)).isNull()
        assertThat(json.readTree(deliver(issueEvent()).body()).path("projects").asInt()).isZero()
        verify(gitHubIssueIntakeService, after(4_000).never()).webhookPass()
    }

    @Test
    fun `a burst of events for one project makes one pass`() {
        setSecret()

        listOf("opened", "labeled", "edited").forEach { action ->
            assertThat(deliver(issueEvent(action)).statusCode()).isEqualTo(202)
        }

        verify(gitHubIssueIntakeService, timeout(10_000).times(1)).webhookPass()
        verify(gitHubIssueIntakeService, after(4_000).times(1)).webhookPass()
    }

    @Test
    fun `a bad signature, another repository and a ping run nothing`() {
        setSecret()
        val forged = "it-${UUID.randomUUID()}"

        assertThat(
            deliver(issueEvent(), delivery = forged, signature = GitHubWebhookSignature.sign("not the secret", "x".toByteArray())).statusCode(),
        ).isEqualTo(401)
        assertThat(deliver(issueEvent(), signature = null).statusCode()).isEqualTo(401)
        val elsewhere = deliver(issueEvent(repository = "$owner/another-repo"))
        val ping = deliver("""{"zen":"Keep it logically awesome."}""", event = "ping")

        assertThat(rows(forged)).isZero()
        assertThat(json.readTree(elsewhere.body()).path("projects").asInt()).isZero()
        assertThat(ping.statusCode()).isEqualTo(202)
        verify(gitHubIssueIntakeService, after(4_000).never()).webhookPass()
    }
}
