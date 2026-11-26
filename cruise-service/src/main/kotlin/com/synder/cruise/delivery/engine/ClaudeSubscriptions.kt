package com.synder.cruise.delivery.engine

import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingsEntry
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.tenancy.Tenant
import org.springframework.stereotype.Component

/**
 * Which Claude subscription a project's Claude runs use: the project's own row of
 * [IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN] — an override — else its organization's. A platform row is never one: a server
 * row would hand the server's token to every organization. Nor is the server's environment: an organization with no row
 * has no subscription, whichever organization it is.
 *
 * Read for the tenant it is given, not the thread's: whoever asks passes the tenant a run starts for.
 */
@Component
class ClaudeSubscriptions(
    private val repository: SettingsRepository,
    private val settingsService: SettingsService,
) {
    /**
     * [tenant]'s subscription; null when it has none — no row of it that holds a token. A blank row hides nothing: a
     * project's blank row leaves it its organization's token.
     */
    fun resolve(tenant: Tenant): ClaudeSubscription? {
        // As stored, not trimmed: the settings pages trim a token as it is saved ([ClaudeTokenValidator]), and a row the
        // server's token was once imported into keeps that value byte for byte.
        val (row, token) = credentialRow(repository, settingsService, TOKEN, tenant) ?: return null
        val source = if (row.level == SettingLevel.PROJECT) ClaudeSubscription.Source.PROJECT else ClaudeSubscription.Source.ORG
        return ClaudeSubscription(token, source, ownerOf(tenant))
    }

    /** Whether a Claude run of [tenant] may start: it has a subscription, as every organization needs. */
    fun available(tenant: Tenant): Boolean = resolve(tenant) != null

    private fun ownerOf(tenant: Tenant): String? =
        SettingsLookup
            .pick(repository.findAllByKey(IntegrationKeys.CLAUDE_SUBSCRIPTION_OWNER), tenant)
            ?.takeIf { it.level != SettingLevel.PLATFORM }
            ?.let(settingsService::decrypted)
            ?.trim()
            ?.ifEmpty { null }

    companion object {
        /** Why a Claude run of an organization with no subscription does not start. */
        const val REQUIRED = "Set the Claude subscription in Organization settings → Connections → AI Engine API"

        private const val TOKEN = IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN
    }
}

/**
 * The row of credential [key] — the Claude token, the Anthropic API key — that [tenant]'s Claude runs use, and its value:
 * of the rows of [tenant]'s organization that hold one, the most specific [tenant] sees — its project's, else its
 * organization's. A blank row is no credential and never hides its organization's; a platform row is nobody's: a server row
 * would hand one credential to every organization. Null when there is none.
 */
internal fun credentialRow(
    repository: SettingsRepository,
    settings: SettingsService,
    key: String,
    tenant: Tenant,
): Pair<SettingsEntry, String>? {
    val held =
        repository
            .findAllByKey(key)
            .filter { it.orgId == tenant.orgId && it.level != SettingLevel.PLATFORM }
            .mapNotNull { row -> settings.decrypted(row).takeIf { it.isNotBlank() }?.let { row to it } }
    val row = SettingsLookup.pick(held.map { it.first }, tenant) ?: return null
    return held.first { it.first === row }
}
