package com.synder.cruise.sources

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.Integration
import com.synder.cruise.integration.IntegrationAvailability
import com.synder.cruise.integration.domain.OrgIntegration
import com.synder.cruise.integration.repository.OrgIntegrationRepository
import com.synder.cruise.settings.domain.SettingsCategory
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.tenancy.TenantSource
import com.synder.cruise.tenancy.TestTenancy
import org.mockito.Mockito

/**
 * The connector settings of an example organization: what a test starts from. They are the tests' own — one file a
 * section under `sources/` in the test resources — so a test neither names nor depends on what a migration seeded for
 * one organization: its site is `acme.atlassian.net`, its product's `app.example.com`, its data API has the recipes `job`
 * and `account`. A file is laid out to be read; a value is the same JSON as a save stores it.
 */
internal object ExampleSources {
    private val mapper = ObjectMapper()

    /** Setting key → the example organization's value, every connector's section among them. */
    val values: Map<String, String> by lazy {
        SourceSettingKeys.ALL.associateWith { key ->
            stored("sources/${key.substringAfter("sources.")}.json")
        }
    }

    private fun stored(resource: String): String {
        val stream = ExampleSources::class.java.classLoader.getResourceAsStream(resource) ?: error("$resource is not on the classpath")
        return stream.use { mapper.readTree(it).toString() }
    }
}

/** A [SourceSettings] over the example organization's values, for tests whose subject is not the settings themselves. */
internal fun canonicalSourceSettings(): SourceSettings = sourceSettingsOf(ExampleSources.values)

/**
 * A [SourceSettings] that answers [values] by key, and nothing for any other key. The repository answers through its
 * default answer rather than a stubbing: a test class with strict stubs that never reads a source must not fail on it.
 * Every integration is available to the seed project's organization unless [values] restricts some
 * (`platform.restricted-integrations`): then those made available to it are [enabled].
 */
internal fun sourceSettingsOf(
    values: Map<String, String>,
    enabled: Set<Integration> = emptySet(),
): SourceSettings {
    val repository =
        Mockito.mock(SettingsRepository::class.java) { invocation ->
            if (invocation.method.name != "findAllByKey") return@mock null
            val key = invocation.getArgument<String>(0)
            listOfNotNull(values[key]?.let { SettingsEntry(key = key, value = it, category = SettingsCategory.DELIVERY_SETTING) })
        }
    val resolver = DeliverySettingsResolver(SettingsLookup(repository) { TestTenancy.SEED })
    return SourceSettings(resolver, availabilityOf(resolver, enabled) { TestTenancy.SEED })
}

/**
 * The integrations available as [settings] restricts them (`platform.restricted-integrations`, none when unset), those in
 * [enabled] made available to whichever organization asks — the tenant [tenants] names.
 */
internal fun availabilityOf(
    settings: DeliverySettingsResolver,
    enabled: Set<Integration> = emptySet(),
    tenants: TenantSource,
): IntegrationAvailability {
    val rows =
        Mockito.mock(OrgIntegrationRepository::class.java) { invocation ->
            when (invocation.method.name) {
                "existsByOrgIdAndIntegration" -> enabled.any { it.name == invocation.getArgument<String>(1) }
                "findByOrgId" -> enabled.map { OrgIntegration(invocation.getArgument(0), it.name) }
                else -> null
            }
        }
    return IntegrationAvailability(settings, rows, tenants)
}
