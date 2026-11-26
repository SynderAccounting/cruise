package com.synder.cruise.security.controller

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.Audited
import com.synder.cruise.integration.IntegrationAvailability
import com.synder.cruise.security.dto.OrganizationCapabilities
import com.synder.cruise.security.dto.OrganizationResponse
import com.synder.cruise.security.dto.QaRequest
import com.synder.cruise.security.dto.UpdateOrganizationRequest
import com.synder.cruise.security.service.OrganizationAdministrationService
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.shared.text.TextRules
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationProfile
import com.synder.cruise.tenancy.repository.OrganizationRepository
import jakarta.validation.Valid
import java.util.UUID
import org.springframework.http.ResponseEntity
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.Authentication
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The caller's organization — the request's tenant names it — and what its pages offer yet ([OrganizationCapabilities]).
 * Any member reads it; a person in no organization is refused. Its MANAGERs change its name and website (Organization
 * settings → Profile); its slug, status and local sessions are the platform's.
 */
@RestController
@RequestMapping("/api/org")
class OrganizationController(
    private val organizations: OrganizationRepository,
    private val integrations: IntegrationAvailability,
    private val organizationAdministrationService: OrganizationAdministrationService,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)

    @GetMapping
    fun get(): ResponseEntity<OrganizationResponse> = ResponseEntity.ok(organization(orgId()).toResponse())

    /**
     * Its name and website, on the row as one transaction loads and saves it: the save then writes those two columns alone
     * ([Organization] is `@DynamicUpdate`), never a session limit or a status a platform admin changed meanwhile, as the
     * merge of a row loaded outside one would. The audit note is set inside it; the audit row is written around the request.
     */
    @PatchMapping
    @PreAuthorize("hasRole('MANAGER')")
    @Audited(action = "update-organization", module = "organization")
    fun update(
        @Valid @RequestBody request: UpdateOrganizationRequest,
    ): ResponseEntity<OrganizationResponse> {
        val orgId = orgId()
        val saved =
            transaction.execute {
                val organization = organization(orgId)
                val changed = mutableListOf<String>()
                request.name?.let { name ->
                    val trimmed = name.trim()
                    require(trimmed.isNotEmpty()) { "The organization's name cannot be empty" }
                    require(TextRules.hasNoControlCharacters(trimmed)) { OrganizationProfile.NAME_CONTROL_PROBLEM }
                    if (trimmed != organization.name) changed += "name ${organization.name} → $trimmed"
                    organization.name = trimmed
                }
                request.website?.let { website ->
                    val trimmed = website.trim().ifEmpty { null }
                    require(trimmed == null || OrganizationProfile.WEBSITE.matches(trimmed)) { OrganizationProfile.WEBSITE_PROBLEM }
                    if (trimmed != organization.website) changed += "website ${trimmed ?: "cleared"}"
                    organization.website = trimmed
                }
                AuditNote.set("${organization.name}: ${changed.joinToString("; ").ifEmpty { "nothing changed" }}")
                organizations.save(organization)
            }!!
        return ResponseEntity.ok(saved.toResponse())
    }

    /**
     * Gives the organization QA — `{"enabled": true}` — or takes it away, as its manager: the same switch a platform
     * administrator has on the organization's page, with the same rule — off is refused (409) while one of its tasks sits in
     * a QA phase ([OrganizationAdministrationService.setQa]). A project of it may have QA switched off for itself (Projects).
     */
    @PutMapping("/qa")
    @PreAuthorize("hasRole('MANAGER')")
    @Audited(action = "set-organization-qa", module = "organization")
    fun qa(
        @RequestBody request: QaRequest,
        authentication: Authentication,
    ): ResponseEntity<OrganizationResponse> {
        val orgId = orgId()
        val enabled = requireNotNull(request.enabled) { "enabled is true or false" }
        val changed = organizationAdministrationService.setQa(orgId, enabled, authentication.name)
        AuditNote.set("QA of ${changed.name} ${if (enabled) "on" else "off"}")
        return ResponseEntity.ok(organization(orgId).toResponse())
    }

    private fun orgId(): UUID =
        TenantContext.get()?.takeUnless { it.isPlatform }?.orgId
            ?: throw AccessDeniedException("You are not a member of any organization")

    private fun organization(orgId: UUID): Organization =
        organizations.findById(orgId).orElseThrow { NotFoundException("Organization not found: $orgId") }

    private fun Organization.toResponse() =
        OrganizationResponse(
            id = id.toString(),
            slug = slug,
            name = name,
            website = website,
            status = status.name,
            localSessions = localSessions,
            capabilities = OrganizationCapabilities(qa = qaEnabled, integrations = integrations.availableTo(id).map { it.name }),
        )
}
