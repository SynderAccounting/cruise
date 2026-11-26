package com.synder.cruise.settings.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.integration.IntegrationAvailability
import com.synder.cruise.settings.dto.SettingsResponse
import com.synder.cruise.settings.dto.UpdateSettingsRequest
import com.synder.cruise.settings.service.SettingsService
import jakarta.validation.Valid
import java.util.UUID
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * A row of an organization's or its projects' settings changed by its id, for the organization's MANAGER; which
 * rows they reach is [SettingsService]'s to say. A row of an integration the organization may not use ([IntegrationAvailability])
 * is refused (409 `INTEGRATION_NOT_AVAILABLE`); the row itself stays.
 */
@RestController
@RequestMapping("/api/settings")
class SettingsController(
    private val settingsService: SettingsService,
    private val integrations: IntegrationAvailability,
) {
    @PutMapping("/{id}")
    @PreAuthorize("hasRole('MANAGER')")
    @Audited(action = "update-settings", module = "settings")
    fun update(
        @PathVariable id: UUID,
        @Valid @RequestBody request: UpdateSettingsRequest,
    ): ResponseEntity<SettingsResponse> {
        integrations.requireKey(settingsService.getById(id).key)
        return ResponseEntity.ok(settingsService.update(id, request))
    }
}
