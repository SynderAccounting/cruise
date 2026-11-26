package com.synder.cruise.security.service

import com.synder.cruise.integration.Integration
import com.synder.cruise.integration.IntegrationAvailability
import com.synder.cruise.integration.domain.OrgIntegration
import com.synder.cruise.integration.repository.OrgIntegrationRepository
import com.synder.cruise.security.dto.AdminIntegration
import com.synder.cruise.security.dto.AdminIntegrationOrganization
import com.synder.cruise.security.dto.AdminOrganizationIntegration
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.settings.repository.SettingsRepository
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * The platform's say over which integrations an organization may use: the catalog with what the platform restricts now and
 * who would lose what it restricts next ([catalog]), an organization's restrictable integrations as its admin page shows them
 * ([of]), and allowing one to it or not ([set]) — a platform ADMIN's alone, the controller's to check and audit. It names the
 * organization explicitly: a platform admin's request runs as nobody.
 *
 * An organization is allowed an integration before the platform restricts it too: restricting it then takes it from no
 * organization that was allowed it. Taking it away keeps every setting the organization saved for it: they are hidden and
 * unused ([IntegrationAvailability]) until it is allowed again.
 */
@Service
class OrganizationIntegrationsService(
    private val organizations: OrganizationRepository,
    private val rows: OrgIntegrationRepository,
    private val users: UserRepository,
    private val settings: SettingsRepository,
    private val availability: IntegrationAvailability,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)

    /**
     * Every integration, in the catalog's order, with whether the platform restricts it now and — for one it may restrict —
     * the organizations with settings of it, each allowed it or not.
     */
    fun catalog(): List<AdminIntegration> {
        val restricted = availability.restricted()
        val allowed = rows.findAll().groupBy({ it.integration }, { it.orgId }).mapValues { it.value.toSet() }
        val names = organizations.findAll().associate { it.id!! to it.name }
        return Integration.entries.map { integration ->
            val allowedTo = allowed[integration.name].orEmpty()
            AdminIntegration(
                id = integration.name,
                title = integration.title,
                section = integration.section.id,
                keys = integration.keys,
                connector = integration.connector,
                restrictable = integration.restrictable,
                restricted = integration in restricted,
                organizationsWithSettings =
                    withSettings(integration)
                        .mapNotNull { id -> names[id]?.let { AdminIntegrationOrganization(id.toString(), it, enabled = id in allowedTo) } }
                        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }),
            )
        }
    }

    /** Every integration the platform may restrict, in the catalog's order: restricted now or not, allowed to [orgId] or not. */
    fun of(orgId: UUID): List<AdminOrganizationIntegration> {
        val restricted = availability.restricted()
        val own = rows.findByOrgId(orgId).associateBy { it.integration }
        val by = own.values.mapNotNull { it.enabledBy }.distinct()
        val emails = if (by.isEmpty()) emptyMap() else users.findAllById(by).associate { it.id!! to it.email }
        return Integration.entries.filter { it.restrictable }.map { view(it, it in restricted, own[it.name], emails) }
    }

    /**
     * Allows [integration] to organization [orgId] or not ([enabled]), as [by]: a row of it made or deleted, on the
     * organization's locked row, in a transaction of its own. Any integration the platform may restrict, restricted now or
     * not — allowed before, it stays available once restricted; one it never restricts (Jira, GitHub, Files, Claude) is a bad
     * request (400). An unknown organization is not found (404).
     */
    fun set(
        orgId: UUID,
        integration: Integration,
        enabled: Boolean,
        by: String,
    ): OrganizationIntegrationChange {
        require(integration.restrictable) { "${integration.title} is never restricted: every organization has it" }
        var name = ""
        val row =
            transaction.execute {
                name = (organizations.findByIdForUpdate(orgId) ?: throw NotFoundException("Organization not found: $orgId")).name
                val existing = rows.findByOrgIdAndIntegration(orgId, integration.name)
                if (enabled) {
                    existing ?: rows.save(OrgIntegration(orgId, integration.name, enabledBy = users.findByEmail(by)?.id))
                } else {
                    existing?.let(rows::delete)
                    null
                }
            }
        logger.info { "${integration.name} ${if (enabled) "allowed" else "not allowed"} to organization $name ($orgId), by $by" }
        val emails = row?.enabledBy?.let { id -> users.findById(id).map { mapOf(id to it.email) }.orElse(emptyMap()) }.orEmpty()
        return OrganizationIntegrationChange(name, view(integration, integration in availability.restricted(), row, emails))
    }

    /**
     * The organizations with a non-empty row of a key of [integration] but its connector's section — which a new organization
     * may start with (`platform.new-organization-settings`) — read as stored, never decrypted. None for one never restricted.
     */
    private fun withSettings(integration: Integration): Set<UUID> {
        if (!integration.restrictable) return emptySet()
        return integration.keys
            .filter { it != integration.connector }
            .flatMap { settings.findAllByKey(it) }
            .filter { it.value.isNotBlank() }
            .mapNotNullTo(mutableSetOf()) { it.orgId }
    }

    private fun view(
        integration: Integration,
        restricted: Boolean,
        row: OrgIntegration?,
        emails: Map<UUID, String>,
    ) = AdminOrganizationIntegration(
        id = integration.name,
        title = integration.title,
        restricted = restricted,
        enabled = row != null,
        available = IntegrationAvailability.rule(restricted, enabledFor = row != null),
        enabledBy = row?.enabledBy?.let { emails[it] },
        enabledAt = row?.enabledAt,
    )
}
