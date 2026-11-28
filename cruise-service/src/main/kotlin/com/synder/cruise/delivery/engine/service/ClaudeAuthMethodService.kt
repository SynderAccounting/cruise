package com.synder.cruise.delivery.engine.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.ClaudeCredentials
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.delivery.engine.EngineSubscriptionPolicy
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingSaved
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsLookup
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import mu.KotlinLogging
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

private val logger = KotlinLogging.logger {}

/**
 * The method Claude's runs sign in by — `delivery.engine-auth` → `anthropic.method` — follows a token or an API key saved
 * where nothing would use it, so that a credential set is a credential used:
 * - the organization's, on AI Engine API: while its default names the other method and the organization has no credential
 *   of that one, the default becomes the method saved, and its projects without a choice of their own follow it;
 * - a project's own, in its settings: the project runs by it — its own Engine auth names the method saved — whatever its
 *   organization's default, unless the project chose a method itself and has that one's credential, its own or its
 *   organization's.
 *
 * Nothing else changes: another level's choice, the other engines' methods, a choice whose credential is there. And
 * [switchOrganization], AI Engine API's switch: the organization's default set to a method by a manager.
 */
@Service
class ClaudeAuthMethodService(
    private val credentials: ClaudeCredentials,
    private val rows: SettingsRepository,
    private val settingsService: SettingsService,
    private val projects: ProjectRepository,
    private val policy: EngineSubscriptionPolicy,
) {
    /** A token or an API key saved — in the same transaction, so the method changes with it or not at all. */
    @EventListener
    fun on(event: SettingSaved) {
        val saved = METHOD_OF[event.key] ?: return
        val orgId = event.orgId ?: return
        when (event.level) {
            SettingLevel.ORG -> followOrganization(orgId, saved)
            SettingLevel.PROJECT -> event.projectId?.let { followProject(orgId, it, saved) }
            SettingLevel.PLATFORM -> Unit
        }
    }

    /** Organization [orgId]'s default method of Claude becomes [method]; its projects without their own choice follow it. */
    @Transactional
    fun switchOrganization(
        orgId: UUID,
        method: AuthMethod,
    ) {
        val organization = Tenant(orgId, null)
        if (credentials.methodFor(organization) == method) return
        name(SettingLevel.ORG, organization, method)?.let { throw IllegalArgumentException(it) }
    }

    private fun followOrganization(
        orgId: UUID,
        saved: AuthMethod,
    ) {
        val organization = Tenant(orgId, null)
        val chosen = credentials.methodFor(organization)
        if (chosen == saved || credentials.of(organization, chosen) != null) return
        name(SettingLevel.ORG, organization, saved)?.let { logger.info { "Organization $orgId keeps Claude by $chosen: $it" } }
    }

    private fun followProject(
        orgId: UUID,
        projectId: UUID,
        saved: AuthMethod,
    ) {
        val project = projects.findById(projectId).orElse(null) ?: return
        val tenant = Tenant(orgId, projectId, project.storageKey)
        val chosen = credentials.methodFor(tenant)
        if (chosen == saved) return
        val ownChoice = rows.findAllByKey(DeliverySettingKeys.ENGINE_AUTH).any { it.orgId == orgId && it.projectId == projectId }
        if (ownChoice && credentials.of(tenant, chosen) != null) return
        name(SettingLevel.PROJECT, tenant, saved)?.let { logger.info { "Project $projectId keeps Claude by $chosen: $it" } }
    }

    /**
     * [tenant]'s own row of `delivery.engine-auth` on [level] made to name [method] for Claude — from the value it reads now,
     * the other engines' entries kept — through the settings pages' own write. Why not, when that value may not be saved
     * for the organization ([EngineSubscriptionPolicy]); null once it is written.
     */
    private fun name(
        level: SettingLevel,
        tenant: Tenant,
        method: AuthMethod,
    ): String? {
        val now = SettingsLookup.pick(rows.findAllByKey(DeliverySettingKeys.ENGINE_AUTH), tenant)?.let(settingsService::decrypted).orEmpty()
        val value = EngineSelector.withMethod(now, ClaudeEngine.ID, method)
        policy.problemIn(value, tenant.orgId)?.let { return it }
        TenantContext.run(tenant) { settingsService.put(DeliverySettingKeys.ENGINE_AUTH, level, SettingEntryRequest(value)) }
        return null
    }

    private companion object {
        /** The method each of Claude's credentials is for. */
        val METHOD_OF =
            mapOf(
                IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN to AuthMethod.SUBSCRIPTION,
                IntegrationKeys.ANTHROPIC_API_KEY to AuthMethod.API_KEY,
            )
    }
}
