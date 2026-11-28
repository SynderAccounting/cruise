package com.synder.cruise.integration.controller

import com.synder.cruise.integration.IntegrationHealth
import com.synder.cruise.integration.IntegrationNotAvailable
import com.synder.cruise.security.Caller
import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TenantSource
import org.springframework.http.ResponseEntity
import org.springframework.security.access.AccessDeniedException
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/integrations")
class IntegrationHealthController(
    private val integrationHealth: IntegrationHealth,
    private val tenants: TenantSource,
) {
    @GetMapping("/health")
    @PreAuthorize("hasAnyRole('MANAGER', 'PROJECT_MANAGER', 'LEAD')")
    fun health(): ResponseEntity<Map<String, Any>> {
        val results = integrationHealth.checks().mapValues { (_, check) -> checkService(check) }
        val allHealthy = results.values.all { it["status"] == "UP" }
        return ResponseEntity.ok(
            mapOf(
                "status" to if (allHealthy) "UP" else "DEGRADED",
                "services" to results,
            ),
        )
    }

    /**
     * One integration's check, as the open project uses it — its own connection where it overrides its organization's —
     * or, with `level=ORG`, as the organization has it set: a card of organization settings tests the organization's
     * connection, whatever the project the request runs in overrides — the organization manager's alone (403 for a Project
     * Manager or Lead, who tests the project's). One the organization may not use is not tested (409 `INTEGRATION_NOT_AVAILABLE`).
     */
    @GetMapping("/health/{name}")
    @PreAuthorize("hasAnyRole('MANAGER', 'PROJECT_MANAGER', 'LEAD')")
    fun healthOne(
        @PathVariable name: String,
        @RequestParam(required = false) level: SettingLevel?,
    ): ResponseEntity<Map<String, String>> {
        integrationHealth.unavailable(name.lowercase())?.let { throw IntegrationNotAvailable(it) }
        val check =
            integrationHealth.checks()[name.lowercase()]
                ?: return ResponseEntity.badRequest().body(mapOf("status" to "DOWN", "reason" to "Unknown integration: $name"))
        if (level == null || level == SettingLevel.PROJECT) return ResponseEntity.ok(checkService(check))
        require(level == SettingLevel.ORG) { "A connection is tested as a project uses it, or as its organization has it set: level PROJECT or ORG" }
        val organization =
            tenants.current()?.takeUnless { it.isPlatform }?.let { Tenant(it.orgId, null) }
                ?: throw IllegalArgumentException("Open an organization to test its connections")
        if (!Caller.isManager()) throw AccessDeniedException("Only a manager of the organization tests its own connections")
        return ResponseEntity.ok(TenantContext.run(organization) { checkService(check) })
    }

    private fun checkService(check: () -> Boolean): Map<String, String> =
        try {
            if (check()) {
                mapOf("status" to "UP")
            } else {
                mapOf("status" to "DOWN", "reason" to "Health check returned false")
            }
        } catch (e: Exception) {
            mapOf("status" to "DOWN", "reason" to (e.message ?: "Unknown error"))
        }
}
