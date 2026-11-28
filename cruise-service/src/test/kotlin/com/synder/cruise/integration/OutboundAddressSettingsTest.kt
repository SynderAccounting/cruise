package com.synder.cruise.integration

import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantSource
import com.synder.cruise.tenancy.TestTenancy
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.net.InetAddress
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

/**
 * At save time: an organization other than the seed one names only https addresses — `JIRA_URL`,
 * `TEST_SERVER_BASE_URL`, and the addresses inside the source connectors — refused with the field named; the seed organization saves
 * what it always did.
 */
class OutboundAddressSettingsTest {
    private val acme = Tenant(UUID.randomUUID(), UUID.randomUUID(), "acme")

    private fun settings(tenant: Tenant) =
        OutboundAddressSettings(
            OutboundAddressPolicy(
                TenantSource {
                    tenant
                },
                mock(OrganizationRepository::class.java).also {
                    // The seed organization's flag, as the migration sets it.
                    org.mockito.Mockito.`when`(it.findById(SeedTenancy.ORG_ID)).thenReturn(
                        java.util.Optional.of(
                            Organization(slug = "acme", name = "Acme", status = OrganizationStatus.ACTIVE, outboundExempt = true),
                        ),
                    )
                },
                { listOf(InetAddress.getByName("93.184.216.34")) },
                emptyList(),
            ),
        )

    private val git =
        """{"apiUrl":"%s","graphqlUrl":"https://api.github.com/graphql","cloneUrl":"https://github.com/{org}/{repo}.git",""" +
            """"agentCloneUrl":"git@github.com:{org}/{repo}.git","retry":{"attempts":3,"delayMs":1000}}"""

    @Test
    fun `an organization's address that is not https is refused, the field named`() {
        val acmeSettings = settings(acme)

        assertThatThrownBy { acmeSettings.validate(IntegrationKeys.JIRA_URL, "http://jira.acme.example") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage("JIRA_URL must start with https:// — Cruise reaches an organization's services over https only")
        assertThatThrownBy { acmeSettings.validate(IntegrationKeys.TEST_SERVER_BASE_URL, "ftp://deploy.acme.example") }
            .hasMessageStartingWith("TEST_SERVER_BASE_URL must start with https://")
        assertThatThrownBy { acmeSettings.validate(SourceSettingKeys.GIT, git.format("http://ghe.acme.example/api/v3")) }
            .hasMessageStartingWith("apiUrl of sources.git must start with https://")
        // The portal's own clones.
        assertThatThrownBy {
            acmeSettings.validate(
                SourceSettingKeys.GIT,
                git.format("https://api.github.com").replace("https://github.com/{org}", "http://github.com/{org}"),
            )
        }.hasMessageStartingWith("cloneUrl of sources.git must start with https://")
        assertThatThrownBy {
            acmeSettings.validate(
                SourceSettingKeys.CONFLUENCE,
                """{"enabled":true,"siteUrl":"https://acme.atlassian.net","apiUrl":"http://10.0.0.5"}""",
            )
        }.hasMessageStartingWith("apiUrl of sources.confluence must start with https://")
    }

    @Test
    fun `an organization's https addresses are saved as they are, an agent's ssh clone address too`() {
        val acmeSettings = settings(acme)

        assertThat(acmeSettings.validate(IntegrationKeys.JIRA_URL, "https://acme.atlassian.net")).isEqualTo("https://acme.atlassian.net")
        assertThat(acmeSettings.validate(SourceSettingKeys.GIT, git.format("https://api.github.com"))).isEqualTo(git.format("https://api.github.com"))
        assertThat(acmeSettings.validate(SourceSettingKeys.DATA_API, "")).isEmpty()
        assertThat(acmeSettings.validate(SourceSettingKeys.FIGMA, "not json")).describedAs("left to the connector's own check").isEqualTo("not json")
        assertThat(acmeSettings.validate("delivery.github-org", "http-looking-name")).isEqualTo("http-looking-name")
    }

    @Test
    fun `the seed organization saves any address, as it always did`() {
        val seed = settings(TestTenancy.SEED)

        assertThat(
            seed.validate(IntegrationKeys.TEST_SERVER_BASE_URL, "http://servers.internal:8080"),
        ).isEqualTo("http://servers.internal:8080")
        assertThat(
            seed.validate(SourceSettingKeys.GIT, git.format("http://ghe.internal/api/v3")),
        ).isEqualTo(git.format("http://ghe.internal/api/v3"))
    }
}
