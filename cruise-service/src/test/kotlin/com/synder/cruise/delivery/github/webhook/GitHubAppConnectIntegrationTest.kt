package com.synder.cruise.delivery.github.webhook

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.github.webhook.domain.GitHubAppInstallation
import com.synder.cruise.delivery.github.webhook.repository.GitHubAppInstallationRepository
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import java.util.concurrent.ThreadLocalRandom
import javax.sql.DataSource
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.context.bean.override.mockito.MockitoBean

/**
 * Connect the GitHub App (ACME-1460) against the database, GitHub stubbed: a manager's GitHub account connects the
 * installations it reaches on the GitHub organization of one of the organization's projects — not one on another account,
 * not one another organization connected — and only from the browser and by the person that started it.
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class GitHubAppConnectIntegrationTest {
    @Autowired lateinit var connect: GitHubAppConnect

    @Autowired lateinit var installations: GitHubAppInstallationRepository

    @Autowired lateinit var settingsService: SettingsService

    @Autowired lateinit var settingsRows: SettingsRepository

    @Autowired lateinit var settings: DeliverySettingsResolver

    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var dataSource: DataSource

    @MockitoBean lateinit var oauth: GitHubAppOAuth

    private val jdbc by lazy { JdbcTemplate(dataSource) }
    private val owner = "Acme-GH-${UUID.randomUUID().toString().take(6)}"
    private val first = ThreadLocalRandom.current().nextLong(2_000_000_000L, 3_000_000_000L)
    private val onOwner = GitHubAppInstallationRef(first, owner, "Organization")
    private val personal = GitHubAppInstallationRef(first + 1, "someone-${UUID.randomUUID().toString().take(6)}", "User")
    private val globexOwn = GitHubAppInstallationRef(first + 2, owner, "Organization")
    private lateinit var fixture: TenancyFixture

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "github-app-${UUID.randomUUID().toString().take(6)}")
        jdbc.update(
            "INSERT INTO settings (key, value, category, encrypted, org_id, project_id) VALUES (?, ?, 'DELIVERY_SETTING', false, ?, ?)",
            DeliverySettingKeys.GITHUB_ORG,
            owner.lowercase(),
            fixture.acmeWeb.orgId,
            fixture.acmeWeb.projectId,
        )
        settings.evict()
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("github-app-test-admin@platform.example", null, listOf(SimpleGrantedAuthority("ROLE_ADMIN")))
        try {
            TenantContext.runAsNobody { settingsService.putPlatform(PlatformSettingKeys.GITHUB_APP_WEBHOOK_SECRET, SettingEntryRequest("secret")) }
        } finally {
            SecurityContextHolder.clearContext()
        }
        settings.evict()
        `when`(oauth.available).thenReturn(true)
        `when`(oauth.authorizeUrl(anyString())).thenAnswer { "https://github.example/login/oauth/authorize?state=${it.arguments[0]}" }
        `when`(oauth.exchange("code-1")).thenReturn("user-token-1")
        `when`(oauth.installations("user-token-1")).thenReturn(listOf(onOwner, personal, globexOwn))
    }

    @AfterEach
    fun tearDown() {
        settingsRows.deleteAll(settingsRows.findAllByKey(PlatformSettingKeys.GITHUB_APP_WEBHOOK_SECRET))
        jdbc.update("DELETE FROM github_app_installations WHERE installation_id BETWEEN ? AND ?", first, first + 2)
        fixture.close()
        settings.evict()
    }

    private fun stateOf(start: GitHubAppConnectStart) = start.authorizeUrl.substringAfter("state=")

    @Test
    fun `the installations the account reaches on a project's GitHub organization are connected, the others are not`() {
        installations.save(GitHubAppInstallation(installationId = globexOwn.installationId, orgId = fixture.globexWeb.orgId, accountLogin = owner))
        val orgId = fixture.acmeWeb.orgId
        val started = connect.start(orgId, "boss@acme.example")
        assertThat(stateOf(started)).startsWith(GitHubAppConnect.STATE_PREFIX)

        val result = connect.complete(orgId, "Boss@acme.example", stateOf(started), "code-1", started.nonce)

        assertThat(result.connected).containsExactly(owner)
        assertThat(result.elsewhere).containsExactly(owner)
        assertThat(result.skipped).containsExactly(personal.login)
        assertThat(result.status.installations.map { it.installationId }).containsExactly(onOwner.installationId)
        assertThat(
            result.status.installations
                .single()
                .connectedBy,
        ).isEqualTo("boss@acme.example")
        // Globex keeps its own installation.
        assertThat(installations.findByInstallationId(globexOwn.installationId)?.orgId).isEqualTo(fixture.globexWeb.orgId)
        assertThat(installations.findByInstallationId(personal.installationId)).isNull()

        // Connecting again keeps it; disconnecting removes it.
        val again = connect.start(orgId, "boss@acme.example")
        assertThat(connect.complete(orgId, "boss@acme.example", stateOf(again), "code-1", again.nonce).connected).containsExactly(owner)
        assertThat(connect.disconnect(orgId, onOwner.installationId)).isTrue()
        assertThat(connect.status(orgId).installations).isEmpty()
    }

    @Test
    fun `a code brought to another browser, by another person or to another organization connects nothing`() {
        val orgId = fixture.acmeWeb.orgId
        val started = connect.start(orgId, "boss@acme.example")

        assertThatThrownBy { connect.complete(orgId, "boss@acme.example", stateOf(started), "code-1", "another-browser") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("start it again")

        val byAnother = connect.start(orgId, "boss@acme.example")
        assertThatThrownBy { connect.complete(orgId, "someone@acme.example", stateOf(byAnother), "code-1", byAnother.nonce) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("started by another person")

        val elsewhere = connect.start(orgId, "boss@acme.example")
        assertThatThrownBy { connect.complete(fixture.globexWeb.orgId, "boss@acme.example", stateOf(elsewhere), "code-1", elsewhere.nonce) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("in another organization")
        verify(oauth, never()).exchange("code-1")
        assertThat(installations.findByInstallationId(onOwner.installationId)).isNull()
    }

    @Test
    fun `GitHub's refusal of the code is the request's fault`() {
        `when`(oauth.exchange("stale")).thenThrow(GitHubRefused("GitHub refused the code: bad_verification_code"))
        val orgId = fixture.acmeWeb.orgId
        val started = connect.start(orgId, "boss@acme.example")

        assertThatThrownBy { connect.complete(orgId, "boss@acme.example", stateOf(started), "stale", started.nonce) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("bad_verification_code")
    }
}
