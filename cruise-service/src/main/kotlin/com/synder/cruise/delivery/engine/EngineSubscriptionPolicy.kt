package com.synder.cruise.delivery.engine

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.settings.service.SettingValidator
import com.synder.cruise.tenancy.TenantSource
import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.util.UUID
import org.springframework.context.annotation.Lazy
import org.springframework.stereotype.Component

/**
 * Codex and Gemini by subscription only where the platform allows it. Their subscription is a login
 * kept on this server — the CLI's own sign-in in a project's HOME ([AgentEngine.subscriptionIsServerLogin]) — not a
 * credential the organization set, so it runs only in an organization a platform admin allows
 * ([com.synder.cruise.tenancy.domain.Organization.engineSubscriptions]). Every other
 * organization runs them here by their API keys, and its own subscriptions through its own agents. Claude's subscription is
 * the organization's own token and is never held to this.
 *
 * Asked twice: at a session's launch ([refusal], through the local-session gate), and when `delivery.engine-auth` is saved
 * for a project or as an organization's default ([validate], a 400) — a value that names such a subscription is refused in
 * an organization that is not allowed — and in the new-organization template ([problemIn] with no organization). A platform
 * row — no organization's — is not refused: an organization that is not allowed is refused at its launch. Read fresh: a
 * platform admin's switch counts at the next start or save.
 */
@Component
class EngineSubscriptionPolicy(
    private val organizations: OrganizationRepository,
    private val tenants: TenantSource,
    /** The engines by id, for a save's check; lazy: the engines' beans need the settings that ask this one. */
    @Lazy private val engines: AgentEngineRegistry,
) : SettingValidator {
    /** Whether organization [orgId] may run [engine] by its subscription: always for Claude, else where the platform allows it. */
    fun allowed(
        engine: AgentEngine,
        orgId: UUID?,
    ): Boolean {
        if (!engine.subscriptionIsServerLogin) return true
        return orgId != null && organizations.findById(orgId).map { it.engineSubscriptions }.orElse(false)
    }

    /** Why [engine] by [method] may not run for organization [orgId] — a server login it is not allowed — or null when it may. */
    fun refusal(
        engine: AgentEngine,
        method: AuthMethod,
        orgId: UUID?,
    ): String? = if (method == AuthMethod.SUBSCRIPTION && !allowed(engine, orgId)) sentence(engine) else null

    /** `delivery.engine-auth` saved for the current organization: no subscription it may not run. */
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != DeliverySettingKeys.ENGINE_AUTH) return value
        val orgId = tenants.current()?.takeUnless { it.isPlatform }?.orgId ?: return value
        problemIn(value, orgId)?.let { throw IllegalArgumentException(it) }
        return value
    }

    /**
     * Why [value], a value of `delivery.engine-auth`, may not be saved for organization [orgId]: the first subscription it
     * names that the organization may not run — or null. With no organization ([orgId] null) no such subscription is
     * allowed: what the new-organization template is checked with, whoever checks it — every new organization starts not
     * allowed.
     */
    fun problemIn(
        value: String,
        orgId: UUID?,
    ): String? {
        if (value.isBlank()) return null
        val named = runCatching { MAPPER.readTree(value) }.getOrNull()?.takeIf { it.isObject } ?: return null
        for ((engineId, entry) in named.properties()) {
            val engine = engines.byId(engineId) ?: continue
            val method = entry?.get("method")?.takeIf { it.isTextual }?.asText() ?: continue
            if (AuthMethod.fromSetting(method, engine.defaultAuth) == AuthMethod.SUBSCRIPTION && !allowed(engine, orgId)) {
                return sentence(engine)
            }
        }
        return null
    }

    companion object {
        private val MAPPER = ObjectMapper()

        /** What a run of [engine] by a subscription it may not use is refused with. */
        fun sentence(engine: AgentEngine): String =
            "${engine.displayName} by subscription runs only in organizations the platform allows — use ${engine.apiKeyLabel} " +
                "(Organization settings → Connections → AI Engine API)"
    }
}
