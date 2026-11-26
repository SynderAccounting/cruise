package com.synder.cruise.sources

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.integration.Integration
import com.synder.cruise.integration.IntegrationAvailability
import com.synder.cruise.settings.domain.SettingScopes
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.service.SettingDeleteGuard
import com.synder.cruise.settings.service.SettingValidator
import java.util.concurrent.ConcurrentHashMap
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.server.ResponseStatusException

/**
 * Each source connector's configuration, read from its setting — edited where [PLACES] says.
 *
 * There is no fallback in the code: what a Jira, a GitHub or a Figma is told to read lives in the setting, which the
 * migration seeds with what the portal always did. So the setting must stay usable — a save that would break it is
 * refused with every problem named, and it cannot be deleted. A setting that is missing anyway is an error that names
 * it, not a guess.
 *
 * The connectors nothing else depends on ([SourceSettingKeys.OPTIONAL]) are off while their section is blank or says
 * `enabled` false: their accessors answer null, and a blank save is how a section is cleared. They are off too, whatever
 * their section says, in an organization that may not use their integration ([IntegrationAvailability]): a section saved
 * before it became unavailable stays, unread.
 */
@Component
class SourceSettings(
    private val settings: DeliverySettingsResolver,
    private val availability: IntegrationAvailability,
) : SettingValidator,
    SettingDeleteGuard {
    private val mapper = ObjectMapper()

    /** Key → the value last parsed and what it parsed to: the settings cache already hands back the same string until a save. */
    private val parsed = ConcurrentHashMap<String, Pair<String, Any>>()

    fun jira(): JiraSourceConfig = config(SourceSettingKeys.JIRA) { JiraSourceConfig.parse(it, mapper) }

    fun git(): GitSourceConfig = config(SourceSettingKeys.GIT) { GitSourceConfig.parse(it, mapper) }

    fun figma(): FigmaSourceConfig = config(SourceSettingKeys.FIGMA) { FigmaSourceConfig.parse(it, mapper) }

    fun collector(): CollectorConfig = config(SourceSettingKeys.COLLECTOR) { CollectorConfig.parse(it, mapper) }

    fun phases(): PhaseReadingConfig = config(SourceSettingKeys.PHASES) { PhaseReadingConfig.parse(it, mapper) }

    /** Confluence, or null while it is off. */
    fun confluence(): ConfluenceSourceConfig? = confluenceSection()?.takeIf { it.enabled }

    /** The Confluence section as written, on or off — what a connection test tries; null while it is blank, or unavailable. */
    fun confluenceSection(): ConfluenceSourceConfig? = optionalConfig(SourceSettingKeys.CONFLUENCE) { ConfluenceSourceConfig.parse(it, mapper) }

    /** The data API, or null while it is off. */
    fun dataApi(): DataApiSourceConfig? = dataApiSection()?.takeIf { it.enabled }

    /** The data API's section as written, on or off; null while it is blank, or unavailable. */
    fun dataApiSection(): DataApiSourceConfig? = optionalConfig(SourceSettingKeys.DATA_API) { DataApiSourceConfig.parse(it, mapper) }

    /** CloudWatch Logs, or null while it is off. */
    fun cloudwatch(): CloudWatchSourceConfig? = cloudwatchSection()?.takeIf { it.enabled }

    /** The CloudWatch section as written, on or off; null while it is blank, or unavailable. */
    fun cloudwatchSection(): CloudWatchSourceConfig? = optionalConfig(SourceSettingKeys.CLOUDWATCH) { CloudWatchSourceConfig.parse(it, mapper) }

    /** Whether the current organization may use [integration] ([IntegrationAvailability]): the collector's Figma links are off without it. */
    fun available(integration: Integration): Boolean = availability.isAvailable(integration)

    /** The connectors besides Jira whose sources a snapshot of the current organization may hold: those it may use. */
    fun snapshotConnectors(): Set<Integration> = Integration.SNAPSHOT_CONNECTORS.filterTo(linkedSetOf(), availability::isAvailable)

    /** A connector's setting is stored only if it parses — compact, in its own order, trailing slashes of addresses trimmed. */
    override fun validate(
        key: String,
        value: String,
    ): String {
        val parse = parserOf(key) ?: return value
        if (value.isBlank()) {
            if (key in SourceSettingKeys.OPTIONAL) return ""
            throw unprocessable("$key cannot be empty: ${READERS.getValue(key)} depend on it")
        }
        val config =
            try {
                parse(value)
            } catch (e: SourceConfigException) {
                throw unprocessable(e.message ?: "$key is not a usable configuration")
            }
        return mapper.writeValueAsString(config)
    }

    /**
     * The row on the level a connector's key belongs to ([SettingScopes.levelOf]) is the one the portal falls back to, so
     * it cannot go; a row of the key on another level — a project's own over its organization's — can: the row on the
     * key's own level is read again.
     */
    override fun checkDeletable(entry: SettingsEntry) {
        val key = entry.key
        if (key in SourceSettingKeys.ALL && entry.level == SettingScopes.levelOf(key, entry.category)) {
            throw unprocessable("$key cannot be deleted: ${READERS.getValue(key)} depend on it. Edit it under ${PLACES.getValue(key)} instead")
        }
    }

    private fun parserOf(key: String): ((String) -> Map<String, Any>)? =
        when (key) {
            SourceSettingKeys.JIRA -> { json -> JiraSourceConfig.parse(json, mapper).toJson() }
            SourceSettingKeys.GIT -> { json -> GitSourceConfig.parse(json, mapper).toJson() }
            SourceSettingKeys.FIGMA -> { json -> FigmaSourceConfig.parse(json, mapper).toJson() }
            SourceSettingKeys.COLLECTOR -> { json -> CollectorConfig.parse(json, mapper).toJson() }
            SourceSettingKeys.PHASES -> { json -> PhaseReadingConfig.parse(json, mapper).toJson() }
            SourceSettingKeys.CONFLUENCE -> { json -> ConfluenceSourceConfig.parse(json, mapper).toJson() }
            SourceSettingKeys.DATA_API -> { json -> DataApiSourceConfig.parse(json, mapper).toJson() }
            SourceSettingKeys.CLOUDWATCH -> { json -> CloudWatchSourceConfig.parse(json, mapper).toJson() }
            else -> null
        }

    private inline fun <reified T : Any> config(
        key: String,
        parse: (String) -> T,
    ): T {
        val raw = settings.requireString(key)
        parsed[key]?.let { (seen, value) -> if (seen == raw && value is T) return value }
        val value =
            try {
                parse(raw)
            } catch (e: SourceConfigException) {
                throw IllegalStateException("Setting '$key' cannot be used — fix it under ${PLACES.getValue(key)}: ${e.message}", e)
            }
        parsed[key] = raw to value
        return value
    }

    /** An optional section: null while it is missing or blank, or its integration is not available; parsed like any other otherwise. */
    private inline fun <reified T : Any> optionalConfig(
        key: String,
        parse: (String) -> T,
    ): T? {
        if (!availability.isAvailableKey(key)) return null
        if (settings.getString(key, "").isBlank()) return null
        return config(key, parse)
    }

    private fun unprocessable(message: String) = ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, message)

    private companion object {
        /** Who stops working without each setting — what a refusal names. */
        val READERS =
            mapOf(
                SourceSettingKeys.JIRA to "the portal's Jira reads",
                SourceSettingKeys.GIT to "GitHub calls and repository clones",
                SourceSettingKeys.FIGMA to "design reads",
                SourceSettingKeys.COLLECTOR to "task snapshots",
                SourceSettingKeys.PHASES to "whether the phases read the snapshot besides the Jira excerpt",
                SourceSettingKeys.CONFLUENCE to "Confluence reads",
                SourceSettingKeys.DATA_API to "data API reads",
                SourceSettingKeys.CLOUDWATCH to "log reads",
            )

        /**
         * Where each setting is edited — what a refusal points at: a connector on its connection's card of Organization
         * settings, the phases on the project's settings, the collector on the Server tab of the platform's administrators.
         */
        val PLACES =
            mapOf(
                SourceSettingKeys.JIRA to "Organization settings → Jira",
                SourceSettingKeys.GIT to "Organization settings → GitHub",
                SourceSettingKeys.FIGMA to "Organization settings → Figma",
                SourceSettingKeys.COLLECTOR to "Settings → Server → Sources",
                SourceSettingKeys.PHASES to "Settings → Project → Sources",
                SourceSettingKeys.CONFLUENCE to "Organization settings → Confluence",
                SourceSettingKeys.DATA_API to "Organization settings → Data API",
                SourceSettingKeys.CLOUDWATCH to "Organization settings → CloudWatch Logs",
            )
    }
}
