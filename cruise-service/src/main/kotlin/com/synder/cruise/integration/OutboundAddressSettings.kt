package com.synder.cruise.integration

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.settings.service.SettingValidator
import com.synder.cruise.sources.SourceSettingKeys
import org.springframework.stereotype.Component

/**
 * The addresses an organization's connections name are https ones, checked at save time: for every organization that
 * is not exempt ([OutboundAddressPolicy.applies]), on its own level and a project's, `JIRA_URL`, `TEST_SERVER_BASE_URL` and the
 * addresses inside the source connectors' settings — a save naming any other is refused (400) with the field named. Quick
 * feedback only: where an address resolves is asked at every request ([OutboundAddressPolicy.check]), since DNS changes.
 * The portal's own clone template (`cloneUrl`) is one of them; the address an external agent is told to clone
 * from (`agentCloneUrl`) is not: the agent clones on its own machine. A value that is not a setting's JSON is left to the
 * setting's own check.
 */
@Component
class OutboundAddressSettings(
    private val addresses: OutboundAddressPolicy,
) : SettingValidator {
    private val mapper = ObjectMapper()

    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key in FIELDS && addresses.applies()) requireHttps(key, value)
        return value
    }

    /**
     * Refuses [value] of [key] (400) when an address it names is not https — whoever's value it is: a new organization's
     * starting value ([com.synder.cruise.security.service.NewOrganizationTemplate]) is never an exempt one's.
     */
    fun requireHttps(
        key: String,
        value: String,
    ) {
        val fields = FIELDS[key] ?: return
        if (value.isBlank()) return
        val named = if (fields.isEmpty()) listOf(key to value.trim()) else inside(key, value, fields)
        named.firstOrNull { (_, address) -> !address.startsWith(HTTPS, ignoreCase = true) }?.let { (name, _) ->
            throw IllegalArgumentException("$name must start with $HTTPS — Cruise reaches an organization's services over https only")
        }
    }

    /** The addresses [value], [key]'s JSON, holds in [fields], each named as the refusal names it; none it cannot read. */
    private fun inside(
        key: String,
        value: String,
        fields: List<String>,
    ): List<Pair<String, String>> {
        val tree = runCatching { mapper.readTree(value) }.getOrNull()?.takeIf { it.isObject } ?: return emptyList()
        return fields.mapNotNull { field -> tree.get(field)?.takeIf { it.isTextual }?.let { "$field of $key" to it.asText().trim() } }
    }

    companion object {
        private const val HTTPS = "https://"
        private val MAPPER = ObjectMapper()

        /**
         * The addresses [value] of [key] names, by field ("" for a setting that is the address itself); none for a key that
         * names no address, or JSON that cannot be read.
         */
        fun addressesOf(
            key: String,
            value: String,
        ): Map<String, String> {
            val fields = FIELDS[key] ?: return emptyMap()
            if (fields.isEmpty()) return mapOf("" to value.trim())
            val tree = runCatching { MAPPER.readTree(value) }.getOrNull()?.takeIf { it.isObject } ?: return emptyMap()
            return fields.mapNotNull { field -> tree.get(field)?.takeIf { it.isTextual }?.let { field to it.asText().trim() } }.toMap()
        }

        /** The settings that name an address, and where it is in each: none for one that is the address itself. */
        val FIELDS: Map<String, List<String>> =
            mapOf(
                IntegrationKeys.JIRA_URL to emptyList(),
                IntegrationKeys.TEST_SERVER_BASE_URL to emptyList(),
                SourceSettingKeys.GIT to listOf("apiUrl", "graphqlUrl", "cloneUrl"),
                SourceSettingKeys.FIGMA to listOf("apiUrl"),
                SourceSettingKeys.CONFLUENCE to listOf("siteUrl", "apiUrl"),
                SourceSettingKeys.DATA_API to listOf("apiUrl"),
            )
    }
}
