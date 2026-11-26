package com.synder.cruise.integration

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingSection
import com.synder.cruise.settings.domain.SettingsCatalog
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.availabilityOf
import com.synder.cruise.tenancy.Tenant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/**
 * Which integrations an organization may use: every one, but one the platform restricts and has not made available to it.
 * The catalog of integrations is the Connections cards' keys, each key of exactly one.
 */
class IntegrationAvailabilityTest {
    private val acme = Tenant(UUID.randomUUID(), UUID.randomUUID())

    /** The availability with `platform.restricted-integrations` at [restricted] (no row when null), and [enabled] made available. */
    private fun availability(
        restricted: String?,
        enabled: Set<Integration> = emptySet(),
        tenant: Tenant? = acme,
    ): IntegrationAvailability {
        val repository =
            Mockito.mock(SettingsRepository::class.java) { call ->
                if (call.method.name != "findAllByKey") return@mock null
                val key = call.getArgument<String>(0)
                listOfNotNull(
                    restricted?.takeIf { key == PlatformSettingKeys.RESTRICTED_INTEGRATIONS }?.let {
                        SettingsEntry(key = key, value = it, category = SettingsCategory.DELIVERY_SETTING)
                    },
                )
            }
        return availabilityOf(DeliverySettingsResolver(SettingsLookup(repository) { tenant }), enabled) { tenant }
    }

    @Test
    fun `the rule - an integration nobody restricts is available, a restricted one only where it was made available`() {
        assertThat(IntegrationAvailability.rule(restricted = false, enabledFor = false)).isTrue()
        assertThat(IntegrationAvailability.rule(restricted = false, enabledFor = true)).isTrue()
        assertThat(IntegrationAvailability.rule(restricted = true, enabledFor = false)).isFalse()
        assertThat(IntegrationAvailability.rule(restricted = true, enabledFor = true)).isTrue()
    }

    @Test
    fun `the data API restricted is not available until it is made available to the organization, and the rest stays as it was`() {
        val restricted = availability("""["DATA_API"]""")
        val enabled = availability("""["DATA_API"]""", enabled = setOf(Integration.DATA_API))

        assertThat(restricted.isAvailable(Integration.DATA_API)).isFalse()
        assertThat(restricted.isAvailableKey(IntegrationKeys.DATA_API_TOKEN)).isFalse()
        assertThat(restricted.isAvailableKey(SourceSettingKeys.DATA_API)).isFalse()
        assertThat(restricted.availableTo(acme.orgId)).containsExactlyElementsOf(Integration.entries - Integration.DATA_API)
        assertThat(enabled.isAvailable(Integration.DATA_API)).isTrue()
        assertThat(enabled.availableTo(acme.orgId)).containsExactlyElementsOf(Integration.entries)
        assertThat(restricted.isAvailableKey(SourceSettingKeys.CONFLUENCE)).isTrue()
        assertThat(restricted.isAvailableKey("delivery.base-branch")).describedAs("a key no integration owns").isTrue()
        assertThatThrownBy { restricted.requireKey(IntegrationKeys.DATA_API_TOKEN) }
            .isInstanceOf(IntegrationNotAvailable::class.java)
            .hasMessageStartingWith("Data API is not available for this organization")
        restricted.requireKey(IntegrationKeys.JIRA_TOKEN)
    }

    @Test
    fun `nothing is restricted while the setting is unset, empty or unreadable`() {
        for (value in listOf(null, "", "[]", "not json", """{"DATA_API": true}""")) {
            assertThat(availability(value).availableTo(acme.orgId)).describedAs("$value").containsExactlyElementsOf(Integration.entries)
        }
    }

    @Test
    fun `no organization uses a restricted integration, and Jira, GitHub, Files and Claude are never restricted`() {
        val nobody = availability("""["data_api", "JIRA", "GITHUB", "FILES", "CLAUDE", "SOMETHING"]""", tenant = null)

        assertThat(nobody.restricted()).containsExactly(Integration.DATA_API)
        assertThat(nobody.isAvailable(Integration.DATA_API)).isFalse()
        assertThat(nobody.isAvailable(Integration.FIGMA)).isTrue()
        assertThat(nobody.isAvailable(Integration.JIRA)).isTrue()
        assertThat(availability("""["DATA_API"]""", tenant = Tenant.PLATFORM).isAvailable(Integration.DATA_API)).isFalse()
    }

    @Test
    fun `the restricted list is stored as integration names the platform may restrict, each once, in the catalog's order`() {
        val check = availability(null)
        val key = PlatformSettingKeys.RESTRICTED_INTEGRATIONS

        assertThat(check.validate(key, """["data_api", " Figma ", "DATA_API"]""")).isEqualTo("""["FIGMA","DATA_API"]""")
        assertThat(check.validate(key, "  ")).isEqualTo("[]")
        assertThat(check.validate("platform.other", "anything")).isEqualTo("anything")
        assertThatThrownBy { check.validate(key, """["JIRA"]""") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("JIRA is never restricted")
        assertThatThrownBy { check.validate(key, """["SHAREPOINT"]""") }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("\"SHAREPOINT\" is no integration")
        assertThatThrownBy { check.validate(key, "DATA_API") }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { check.validate(key, """[1]""") }.isInstanceOf(IllegalArgumentException::class.java)
    }

    /** The catalog of integrations and the Connections cards agree: the UI and the server name the same keys. */
    @Test
    fun `every key of organization settings belongs to exactly one integration, on its card`() {
        val keys = Integration.entries.flatMap { it.keys }

        assertThat(keys).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(SettingsCatalog.of(SettingLevel.ORG).map { it.key })
        Integration.entries.forEach { integration ->
            integration.keys.forEach { key ->
                assertThat(SettingsCatalog.entry(key)?.section).describedAs("$key of $integration").isEqualTo(integration.section)
            }
            integration.connector?.let { assertThat(integration.keys).describedAs(integration.name).contains(it) }
        }
        assertThat(SettingSection.entries.filter { it.page == SettingLevel.ORG })
            .containsExactlyInAnyOrderElementsOf(Integration.entries.map { it.section }.distinct())
        assertThat(Integration.entries.filter { !it.restrictable })
            .containsExactly(Integration.JIRA, Integration.GITHUB, Integration.FILES, Integration.CLAUDE)
        assertThat(Integration.ofConnectionTest("data-api")).isEqualTo(Integration.DATA_API)
        assertThat(Integration.ofConnectionTest("ai-engine-keys")).isNull()
        assertThat(Integration.named("cloudwatch")).isEqualTo(Integration.CLOUDWATCH)
    }
}
