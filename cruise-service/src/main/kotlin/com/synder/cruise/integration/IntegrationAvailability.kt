package com.synder.cruise.integration

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.domain.OrgIntegration
import com.synder.cruise.integration.repository.OrgIntegrationRepository
import com.synder.cruise.settings.domain.PlatformSettingKeys
import com.synder.cruise.settings.service.SettingValidator
import com.synder.cruise.tenancy.TenantSource
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * Which integrations an organization may use: every one, but one the platform restricts (`platform.restricted-integrations`)
 * and a platform ADMIN has not enabled for it ([OrgIntegration]) — the [rule]. An integration that becomes unavailable keeps
 * its saved rows; they are just not used: its keys are left off the settings pages and refused on a write, its credentials
 * read as unset ([CredentialResolver]), its source connector is off ([com.synder.cruise.sources.SourceSettings]), and
 * its connection test is not run ([IntegrationHealth]).
 *
 * The organization asked about is the current tenant's, or one named; with none — the platform's own reads — a restricted
 * integration is not available. Read fresh: the restricted list from the settings cache (evicted on a save), an
 * organization's row by its key — a platform admin's switch counts at once.
 *
 * Also the check of `platform.restricted-integrations` itself ([validate]): a JSON array of integration names the platform
 * may restrict, stored in upper case, each once, in the catalog's order.
 */
@Component
class IntegrationAvailability(
    private val settings: DeliverySettingsResolver,
    private val enabled: OrgIntegrationRepository,
    private val tenants: TenantSource,
) : SettingValidator {
    /** The integrations the platform restricts now; a name the setting holds that is unknown, or never restricted, is left out. */
    fun restricted(): Set<Integration> = restrictedIn(settings.getString(KEY, ""))

    /** Whether organization [orgId] may use [integration]; no organization: the integrations nobody restricts only. */
    fun isAvailable(
        integration: Integration,
        orgId: UUID?,
    ): Boolean {
        if (!integration.restrictable) return true
        val restricted = integration in restricted()
        return rule(restricted, enabledFor = restricted && orgId != null && enabled.existsByOrgIdAndIntegration(orgId, integration.name))
    }

    /** Whether the current organization may use [integration]. */
    fun isAvailable(integration: Integration): Boolean = isAvailable(integration, currentOrg())

    /** Whether settings key [key] may be used now: a key no integration owns always may. */
    fun isAvailableKey(key: String): Boolean = Integration.ofKey(key)?.let(::isAvailable) ?: true

    /** Refuses ([IntegrationNotAvailable]) settings key [key] of an integration the current organization may not use. */
    fun requireKey(key: String) {
        val integration = Integration.ofKey(key) ?: return
        if (!isAvailable(integration)) throw IntegrationNotAvailable(integration)
    }

    /** The integrations organization [orgId] may use, in the catalog's order. */
    fun availableTo(orgId: UUID?): List<Integration> {
        val restricted = restricted()
        if (restricted.isEmpty()) return Integration.entries
        val ownRows = orgId?.let { id -> enabled.findByOrgId(id).map { it.integration }.toSet() }.orEmpty()
        return Integration.entries.filter { rule(it in restricted, enabledFor = it.name in ownRows) }
    }

    /** `platform.restricted-integrations` as it is stored: a JSON array of names the platform may restrict, normalized. */
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != KEY) return value
        if (value.isBlank()) return "[]"
        val node = runCatching { MAPPER.readTree(value) }.getOrNull()
        require(node != null && node.isArray && node.all { it.isTextual }) {
            "$KEY is a JSON array of integration names, such as [\"DATA_API\"] — any of ${restrictable()}"
        }
        val named =
            node.map { it.asText() }.map { name ->
                val integration =
                    Integration.named(name) ?: throw IllegalArgumentException("$KEY: \"$name\" is no integration — any of ${restrictable()}")
                require(integration.restrictable) { "$KEY: ${integration.name} is never restricted — the portal cannot work without it" }
                integration
            }
        return MAPPER.writeValueAsString(Integration.entries.filter { it in named }.map { it.name })
    }

    private fun currentOrg(): UUID? = tenants.current()?.takeUnless { it.isPlatform }?.orgId

    companion object {
        const val KEY = PlatformSettingKeys.RESTRICTED_INTEGRATIONS
        const val CODE = IntegrationNotAvailable.CODE

        private val MAPPER = ObjectMapper()

        /** The availability rule: an integration nobody restricts is available; a restricted one, where it was enabled. */
        fun rule(
            restricted: Boolean,
            enabledFor: Boolean,
        ): Boolean = !restricted || enabledFor

        /** The restrictable integrations named in [value] — a JSON array of names, any case; nothing for anything else. */
        fun restrictedIn(value: String): Set<Integration> {
            if (value.isBlank()) return emptySet()
            val node = runCatching { MAPPER.readTree(value) }.getOrNull()?.takeIf { it.isArray } ?: return emptySet()
            return node
                .mapNotNull { if (it.isTextual) Integration.named(it.asText()) else null }
                .filter { it.restrictable }
                .toCollection(linkedSetOf())
        }

        private fun restrictable(): String = Integration.entries.filter { it.restrictable }.joinToString(", ") { it.name }
    }
}
