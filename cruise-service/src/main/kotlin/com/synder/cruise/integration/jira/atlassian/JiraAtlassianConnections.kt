package com.synder.cruise.integration.jira.atlassian

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.settings.service.SettingsService
import java.time.Instant
import org.springframework.stereotype.Component

/**
 * The organization's [JiraAtlassianConnection], read and written as the `JIRA_OAUTH` setting of the open organization —
 * written by the portal alone ([SettingsService.putPortalKey]), never by a page.
 */
@Component
class JiraAtlassianConnections(
    private val credentials: CredentialResolver,
    private val lookup: SettingsLookup,
    private val settingsService: SettingsService,
    private val mapper: ObjectMapper,
) {
    /** The organization's connection; null when it has none, or its row cannot be read as one. */
    fun stored(): JiraAtlassianConnection? = credentials.resolveOrNull(IntegrationKeys.JIRA_OAUTH)?.let(::parse)

    /**
     * The connection the open project's Jira calls go through: the organization's, unless the project set a Jira token of its
     * own — that project keeps its own account, as before.
     */
    fun inUse(): JiraAtlassianConnection? = stored()?.takeUnless { lookup.effective(IntegrationKeys.JIRA_TOKEN)?.level == SettingLevel.PROJECT }

    /** Saves [connection] as the organization's, committed at once ([SettingsService.putPortalKey]). */
    fun save(connection: JiraAtlassianConnection) = settingsService.putPortalKey(IntegrationKeys.JIRA_OAUTH, write(connection))

    /**
     * Saves [connection] — the one a refresh started from, with its rotated token — only while the organization's row is still
     * that connection: the same site, holding one of the [accepted] tokens. False, and nothing written, when it was removed or
     * connected again meanwhile.
     */
    fun rotate(
        connection: JiraAtlassianConnection,
        accepted: Set<String>,
    ): Boolean =
        settingsService.replacePortalKey(IntegrationKeys.JIRA_OAUTH, write(connection)) { stored ->
            parse(stored)?.let { it.cloudId == connection.cloudId && it.refreshToken in accepted } == true
        }

    /** Removes the organization's connection; false when it had none. */
    fun remove(): Boolean = settingsService.removePortalKey(IntegrationKeys.JIRA_OAUTH)

    internal fun write(connection: JiraAtlassianConnection): String =
        mapper.writeValueAsString(
            mapOf(
                "cloudId" to connection.cloudId,
                "siteUrl" to connection.siteUrl,
                "account" to connection.account,
                "refreshToken" to connection.refreshToken,
                "connectedBy" to connection.connectedBy,
                "connectedAt" to connection.connectedAt.toString(),
            ),
        )

    internal fun parse(value: String): JiraAtlassianConnection? {
        val tree = runCatching { mapper.readTree(value) }.getOrNull()?.takeIf { it.isObject } ?: return null

        fun text(field: String): String? = tree[field]?.asText()?.takeIf { it.isNotBlank() }
        return JiraAtlassianConnection(
            cloudId = text("cloudId") ?: return null,
            siteUrl = text("siteUrl") ?: return null,
            account = text("account").orEmpty(),
            refreshToken = text("refreshToken") ?: return null,
            connectedBy = text("connectedBy").orEmpty(),
            connectedAt = text("connectedAt")?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: Instant.EPOCH,
        )
    }
}
