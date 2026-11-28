package com.synder.cruise.delivery.engine

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.tenancy.Tenant
import org.springframework.stereotype.Component

/**
 * Which credential a project's Claude runs use. The method is `delivery.engine-auth` →
 * `anthropic.method` as the project reads it — its own row, else its organization's default, else the platform's — and the
 * subscription when none of them names one ([ClaudeEngine.DEFAULT_AUTH]): one source of truth, the one the sessions' engine
 * choice reads too ([EngineSelector.methodIn]). The subscription is [ClaudeSubscriptions]'; the API key is the project's own
 * row of [IntegrationKeys.ANTHROPIC_API_KEY] — an override — else its organization's, and never a platform row, as the token
 * never is: a server row would hand one key to every organization. Nor is the server's environment, which a child process
 * never inherits a key from ([com.synder.cruise.shared.process.ChildProcesses]).
 *
 * Read for the tenant it is given, not the thread's, and fresh at every ask — a manager's switch of the method, or a new
 * key, counts at the next start.
 */
@Component
class ClaudeCredentials(
    private val repository: SettingsRepository,
    private val settingsService: SettingsService,
    private val subscriptions: ClaudeSubscriptions,
) {
    /** How [tenant]'s Claude runs sign in: by the subscription, unless its `delivery.engine-auth` says `apiKey` for Claude. */
    fun methodFor(tenant: Tenant): AuthMethod {
        val raw = SettingsLookup.pick(repository.findAllByKey(DeliverySettingKeys.ENGINE_AUTH), tenant)?.let(settingsService::decrypted)
        return EngineSelector.methodIn(raw.orEmpty(), ClaudeEngine.ID, ClaudeEngine.DEFAULT_AUTH)
    }

    /** The credential [tenant]'s Claude runs use now — the one its method names; null when that one is not set. */
    fun inUse(tenant: Tenant): ClaudeCredential? = of(tenant, methodFor(tenant))

    /** [tenant]'s credential of [method], whether or not its runs use it now; null when it has none. */
    fun of(
        tenant: Tenant,
        method: AuthMethod,
    ): ClaudeCredential? =
        when (method) {
            AuthMethod.SUBSCRIPTION -> subscriptions.resolve(tenant)?.let { ClaudeCredential(method, it.token, it.source, it.owner) }
            AuthMethod.API_KEY -> apiKey(tenant)
        }

    /**
     * Why a Claude run of [tenant] may not start for want of its credential — the subscription, or the API key its method
     * names — or null when it has it.
     */
    fun missing(tenant: Tenant): String? {
        val method = methodFor(tenant)
        return if (of(tenant, method) != null) null else requiredFor(method)
    }

    /**
     * [tenant]'s API key: its project's row, else its organization's — never a platform row; null with none. A blank row
     * hides nothing: a project's blank row leaves it its organization's key ([credentialRow]).
     */
    private fun apiKey(tenant: Tenant): ClaudeCredential? {
        val (row, key) = credentialRow(repository, settingsService, IntegrationKeys.ANTHROPIC_API_KEY, tenant) ?: return null
        val source = if (row.level == SettingLevel.PROJECT) ClaudeSubscription.Source.PROJECT else ClaudeSubscription.Source.ORG
        return ClaudeCredential(AuthMethod.API_KEY, key, source, owner = null)
    }

    companion object {
        /** Why a Claude run whose method is the API key does not start: no key is set for its project or its organization. */
        const val API_KEY_REQUIRED = "Claude is set to use an API key, and none is set — Organization settings → Connections → AI Engine API"

        /** Why a Claude run by [method] does not start for want of its credential. */
        fun requiredFor(method: AuthMethod): String =
            when (method) {
                AuthMethod.SUBSCRIPTION -> ClaudeSubscriptions.REQUIRED
                AuthMethod.API_KEY -> API_KEY_REQUIRED
            }
    }
}
