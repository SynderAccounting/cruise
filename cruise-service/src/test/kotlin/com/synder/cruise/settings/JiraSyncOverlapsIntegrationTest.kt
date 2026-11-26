package com.synder.cruise.settings

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.dto.JiraSyncOverlap
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsViewService
import com.synder.cruise.tenancy.TenancyFixture
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.test.context.ActiveProfiles

/**
 * The warning on a project's Jira settings: the organization's other projects whose Jira sync takes the same
 * issues — the same host and Jira project, with labels that meet. Acme has web and api, Globex web ([TenancyFixture]).
 */
@SpringBootTest(properties = ["spring.quartz.auto-startup=false"])
@ActiveProfiles("test")
@Tag("integration")
class JiraSyncOverlapsIntegrationTest {
    @Autowired lateinit var organizations: OrganizationRepository

    @Autowired lateinit var projects: ProjectRepository

    @Autowired lateinit var repository: SettingsRepository

    @Autowired lateinit var settingsViewService: SettingsViewService

    private lateinit var fixture: TenancyFixture

    @BeforeEach
    fun setUp() {
        fixture = TenancyFixture(organizations, projects, "jira-overlaps")
        org(fixture.acme.id!!, IntegrationKeys.JIRA_URL, "https://acme.atlassian.example/")
        org(fixture.globex.id!!, IntegrationKeys.JIRA_URL, "https://acme.atlassian.example")
    }

    @AfterEach
    fun tearDown() {
        SecurityContextHolder.clearContext()
        fixture.close()
    }

    @Test
    fun `a project that syncs the same Jira project with the same label is named on both pages`() {
        sync(fixture.acmeWeb, "SD", "AI")
        sync(fixture.acmeApi, "sd", "ai")

        assertThat(overlapsOf(fixture.acmeWeb)).containsExactly(JiraSyncOverlap("api", "API", "SD", "ai"))
        assertThat(overlapsOf(fixture.acmeApi)).containsExactly(JiraSyncOverlap("web", "Web", "SD", "AI"))
    }

    @Test
    fun `a sync with no label meets any label of the same Jira project`() {
        sync(fixture.acmeWeb, "SD", "AI")
        sync(fixture.acmeApi, "SD", null)

        assertThat(overlapsOf(fixture.acmeWeb)).containsExactly(JiraSyncOverlap("api", "API", "SD", null))
    }

    @Test
    fun `another label, another Jira project, another host or a sync switched off is no overlap`() {
        sync(fixture.acmeWeb, "SD", "AI")
        val label = sync(fixture.acmeApi, "SD", "QA").getValue(DeliverySettingKeys.JIRA_SYNC_LABEL)
        assertThat(overlapsOf(fixture.acmeWeb)).isEmpty()

        label.value = "AI"
        repository.save(label)
        val key = repository.findAllByKey(DeliverySettingKeys.JIRA_PROJECT_KEY).single { it.projectId == fixture.acmeApi.projectId }
        key.value = "OPS"
        repository.save(key)
        assertThat(overlapsOf(fixture.acmeWeb)).isEmpty()

        key.value = "SD"
        repository.save(key)
        val host = project(fixture.acmeApi, IntegrationKeys.JIRA_URL, "https://other.atlassian.example", SettingsCategory.INTEGRATION_TOKEN)
        assertThat(overlapsOf(fixture.acmeWeb)).isEmpty()

        repository.delete(host)
        project(fixture.acmeApi, DeliverySettingKeys.JIRA_SYNC_ENABLED, "false")
        assertThat(overlapsOf(fixture.acmeWeb)).isEmpty()
    }

    @Test
    fun `no warning without a Jira project of its own, for an archived project or another organization's`() {
        sync(fixture.globexWeb, "SD", "AI")
        sync(fixture.acmeApi, "SD", "AI")
        assertThat(overlapsOf(fixture.acmeWeb)).describedAs("web names no Jira project").isEmpty()

        sync(fixture.acmeWeb, "SD", "AI")
        val api = projects.findById(fixture.acmeApi.projectId!!).orElseThrow()
        api.archivedAt = Instant.now()
        projects.save(api)

        assertThat(overlapsOf(fixture.acmeWeb)).describedAs("api is archived, Globex is another organization").isEmpty()
    }

    private fun overlapsOf(tenant: Tenant): List<JiraSyncOverlap> {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken("boss@acme.example", null, listOf(SimpleGrantedAuthority("ROLE_MANAGER")))
        return TenantContext.run(tenant) { settingsViewService.view(SettingLevel.PROJECT).jiraSyncOverlaps }
    }

    /** [tenant]'s Jira project and sync label (none when null); its sync stays on, the default. */
    private fun sync(
        tenant: Tenant,
        jiraProject: String,
        label: String?,
    ): Map<String, SettingsEntry> =
        buildMap {
            put(DeliverySettingKeys.JIRA_PROJECT_KEY, project(tenant, DeliverySettingKeys.JIRA_PROJECT_KEY, jiraProject))
            label?.let { put(DeliverySettingKeys.JIRA_SYNC_LABEL, project(tenant, DeliverySettingKeys.JIRA_SYNC_LABEL, it)) }
        }

    private fun project(
        tenant: Tenant,
        key: String,
        value: String,
        category: SettingsCategory = SettingsCategory.DELIVERY_SETTING,
    ): SettingsEntry = repository.save(SettingsEntry(key, value, category, orgId = tenant.orgId, projectId = tenant.projectId))

    private fun org(
        orgId: UUID,
        key: String,
        value: String,
    ): SettingsEntry = repository.save(SettingsEntry(key, value, SettingsCategory.INTEGRATION_TOKEN, orgId = orgId))
}
