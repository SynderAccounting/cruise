package com.synder.cruise.delivery.engine.service

import com.synder.cruise.delivery.domain.ClaudeCreditPause
import com.synder.cruise.delivery.dto.ClaudeOrganizationApiKey
import com.synder.cruise.delivery.dto.ClaudeOrganizationSubscription
import com.synder.cruise.delivery.dto.ClaudePauseInfo
import com.synder.cruise.delivery.dto.ClaudeProjectSubscription
import com.synder.cruise.delivery.dto.ClaudeSubscriptionStatus
import com.synder.cruise.delivery.dto.ClaudeSubscriptionView
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.ClaudeCredentials
import com.synder.cruise.delivery.engine.ClaudeCreditPauses
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.ClaudeSubscriptions
import com.synder.cruise.delivery.service.ConnectedEngines
import com.synder.cruise.integration.IntegrationKeys
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.settings.service.SettingsService
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.repository.OrganizationRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/**
 * Organization settings → Connections → AI Engine API: the organization's Claude subscription and its Anthropic
 * API key — never either, the last four characters only —, the method its projects run Claude by (its Defaults for
 * projects' `delivery.engine-auth`, read here and set there), the projects with the credential each one uses, a new token
 * or key, and the resume of a paused one. And the banner's question, for any member of a project: is the credential its
 * Claude runs need paused, or missing?
 */
@Service
class OrgClaudeSubscriptionService(
    private val subscriptions: ClaudeSubscriptions,
    private val credentials: ClaudeCredentials,
    private val pauses: ClaudeCreditPauses,
    private val settingsService: SettingsService,
    private val rows: SettingsRepository,
    private val projects: ProjectRepository,
    private val organizations: OrganizationRepository,
    private val connected: ConnectedEngines,
) {
    /**
     * The organization [orgId]'s subscription and API key, each with its open pause, the method its projects run Claude by,
     * and its live projects', each with the credential it uses and that one's open pause.
     */
    @Transactional(readOnly = true)
    fun view(orgId: UUID): ClaudeSubscriptionView {
        val organizationWide = organizationWide(orgId)
        val own = subscriptions.resolve(organizationWide)
        val row = rows.findAllByKey(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN).firstOrNull { it.orgId == orgId && it.projectId == null }
        val key = credentials.of(organizationWide, AuthMethod.API_KEY)
        val keyRow = rows.findAllByKey(IntegrationKeys.ANTHROPIC_API_KEY).firstOrNull { it.orgId == orgId && it.projectId == null }
        return ClaudeSubscriptionView(
            method = credentials.methodFor(organizationWide).name,
            apiKey =
                ClaudeOrganizationApiKey(
                    configured = key != null,
                    last4 = key?.last4,
                    updatedAt = keyRow?.updatedAt,
                    pause = key?.let { pauses.openOf(orgId, it.fingerprint) }?.info(),
                ),
            organization =
                ClaudeOrganizationSubscription(
                    configured = row != null,
                    source = own?.source?.name,
                    last4 = own?.last4,
                    owner = own?.owner,
                    updatedAt = row?.updatedAt,
                    pause = own?.let { pauses.openOf(orgId, it.fingerprint) }?.info(),
                ),
            projects =
                projects.findByOrgIdAndArchivedAtIsNullOrderByCreatedAtAsc(orgId).map { project ->
                    val tenant = tenantOf(project)
                    val subscription = subscriptions.resolve(tenant)
                    val method = credentials.methodFor(tenant)
                    val apiKey = credentials.of(tenant, AuthMethod.API_KEY)
                    val inUse = if (method == AuthMethod.API_KEY) apiKey else credentials.of(tenant, method)
                    ClaudeProjectSubscription(
                        id = project.id!!,
                        key = project.key,
                        name = project.name,
                        source = subscription?.source?.name ?: NONE,
                        last4 = subscription?.last4,
                        owner = subscription?.owner,
                        pause = inUse?.let { pauses.openOf(orgId, it.fingerprint) }?.info(),
                        method = method.name,
                        apiKeySource = apiKey?.source?.name ?: NONE,
                        apiKeyLast4 = apiKey?.last4,
                    )
                },
        )
    }

    /**
     * Replace token: [token] and [owner] become organization [orgId]'s two rows, through the settings pages' own write —
     * encrypted, checked, the caller a manager of the open organization. A pause of the token it replaces ends with it:
     * the new token has a credit of its own, and the old one back later would otherwise come back paused. While the
     * organization's projects run Claude by an API key it does not have, they now run by this token ([ClaudeAuthMethodService]).
     */
    @Transactional
    fun replace(
        orgId: UUID,
        token: String,
        owner: String,
        by: UUID?,
    ) {
        val previous = subscriptions.resolve(organizationWide(orgId))
        settingsService.put(IntegrationKeys.CLAUDE_CODE_OAUTH_TOKEN, SettingLevel.ORG, SettingEntryRequest(token))
        settingsService.put(IntegrationKeys.CLAUDE_SUBSCRIPTION_OWNER, SettingLevel.ORG, SettingEntryRequest(owner.trim()))
        val replaced = subscriptions.resolve(organizationWide(orgId))
        if (previous != null && previous.fingerprint != replaced?.fingerprint) pauses.resume(orgId, previous.fingerprint, by)
    }

    /**
     * Set or replace key: [key] becomes organization [orgId]'s Anthropic API key, through the settings pages' own write —
     * encrypted, trimmed, the caller a manager of the open organization. A pause of the key it replaces ends with it: the
     * new key has a credit — and a validity — of its own. While the organization's projects run Claude by a subscription it
     * does not have, they now run by this key ([ClaudeAuthMethodService]).
     */
    @Transactional
    fun replaceApiKey(
        orgId: UUID,
        key: String,
        by: UUID?,
    ) {
        val previous = credentials.of(organizationWide(orgId), AuthMethod.API_KEY)
        settingsService.put(IntegrationKeys.ANTHROPIC_API_KEY, SettingLevel.ORG, SettingEntryRequest(key))
        val replaced = credentials.of(organizationWide(orgId), AuthMethod.API_KEY)
        if (previous != null && previous.fingerprint != replaced?.fingerprint) pauses.resume(orgId, previous.fingerprint, by)
    }

    /**
     * Resume: ends the open pause of organization [orgId]'s subscription — or its API key, [method] API_KEY — or of the
     * credential the one project [projectId] runs on now — its own or its organization's, [method]'s when it is given. False
     * when it was not paused.
     */
    @Transactional
    fun resume(
        orgId: UUID,
        projectId: UUID?,
        by: UUID?,
        method: AuthMethod? = null,
    ): Boolean {
        val tenant =
            projectId?.let { id ->
                projects
                    .findById(id)
                    .orElse(null)
                    ?.takeIf { it.orgId == orgId }
                    ?.let(::tenantOf)
                    ?: throw NotFoundException("Project $id is not one of this organization's")
            } ?: organizationWide(orgId)
        val credential =
            when {
                method != null -> credentials.of(tenant, method)
                projectId != null -> credentials.inUse(tenant)
                else -> credentials.of(tenant, AuthMethod.SUBSCRIPTION)
            } ?: return false
        return pauses.resume(orgId, credential.fingerprint, by)
    }

    /**
     * What project [tenant]'s pages say about the Claude credential its method needs — its subscription or its API key:
     * paused, with since when, until when — or until a manager resumes it — and why; or missing — and then whether the
     * project has Codex or Gemini connected instead, which leaves the banner nothing to say.
     * Null for a project whose sessions do not run on this server — its credential has nothing to do yet.
     */
    @Transactional(readOnly = true)
    fun statusFor(tenant: Tenant): ClaudeSubscriptionStatus? {
        if (tenant.isPlatform || tenant.projectId == null) return null
        val organization = organizations.findById(tenant.orgId).orElse(null) ?: return null
        if (!organization.localSessions) return null
        val credential = credentials.inUse(tenant)
        val pause = credential?.let { pauses.openOf(tenant.orgId, it.fingerprint) }
        return ClaudeSubscriptionStatus(
            missing = credential == null,
            paused = pause != null,
            pausedAt = pause?.pausedAt,
            resumeAt = pause?.resumeAt,
            owner = credential?.owner,
            reason = pause?.reason,
            method = credentials.methodFor(tenant).name,
            kind = pause?.kind?.name,
            source = credential?.source?.name,
            anotherEngineConnected = credential == null && TenantContext.run(tenant) { connected.anyBesides(ClaudeEngine.ID) },
        )
    }

    /** The organization's own level: its row — never a project's override. */
    private fun organizationWide(orgId: UUID) = Tenant(orgId, null)

    private fun tenantOf(project: Project) = Tenant(project.orgId, project.id, project.storageKey)

    private fun ClaudeCreditPause.info() = ClaudePauseInfo(pausedAt, resumeAt, reason, kind.name)

    private companion object {
        const val NONE = "NONE"
    }
}
