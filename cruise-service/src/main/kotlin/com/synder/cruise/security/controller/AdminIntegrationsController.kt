package com.synder.cruise.security.controller

import com.synder.cruise.security.dto.AdminIntegration
import com.synder.cruise.security.service.OrganizationIntegrationsService
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The catalog of integrations for the platform admin panel: each with its card, the settings keys it owns, whether the
 * platform may restrict it and whether it does now, and the organizations with settings of it, each allowed it or not —
 * what Platform settings → Integrations offers to restrict, and whom restricting one would take it from. A platform ADMIN's
 * alone. Which ones an organization is allowed is set on its own page ([AdminOrganizationsController]).
 */
@RestController
@RequestMapping("/api/admin/integrations")
@PreAuthorize("hasRole('ADMIN')")
class AdminIntegrationsController(
    private val organizationIntegrationsService: OrganizationIntegrationsService,
) {
    @GetMapping
    fun catalog(): List<AdminIntegration> = organizationIntegrationsService.catalog()
}
