package com.synder.cruise.settings.controller

import com.synder.cruise.settings.domain.SettingLevel
import com.synder.cruise.settings.domain.SettingsCatalog
import com.synder.cruise.settings.dto.SettingBatchRequest
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.dto.SettingsResponse
import com.synder.cruise.settings.dto.SettingsView
import com.synder.cruise.settings.service.SettingWrites
import com.synder.cruise.settings.service.SettingsViewService
import jakarta.validation.Valid
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * The settings pages, beside the rows API ([SettingsController]), which stays as it is: a page of the level asked for
 * ([SettingsViewService]), a key set on a level, a project's own value reset to its organization's, and an organization's
 * default for its projects removed. Project and organization settings are a MANAGER's; a project's are its PROJECT_MANAGER's
 * and LEAD's too, but for the Claude subscription and the AI engine keys — the services decide by level and key, so the
 * organization's page and writes stay the MANAGER's (403). The server's are the platform admin panel's
 * (`/api/admin/settings`): its page is refused here (400) and a write on its level too (403). A demo account reads a project's
 * page and nothing else, and changes none of it ([com.synder.cruise.security.domain.DemoAccount]).
 */
@RestController
@RequestMapping("/api/settings")
class SettingsPagesController(
    private val settingsViewService: SettingsViewService,
    private val writes: SettingWrites,
) {
    @GetMapping("/view")
    @PreAuthorize("hasAnyRole('MANAGER', 'PROJECT_MANAGER', 'LEAD', 'DEMO')")
    fun view(
        @RequestParam page: SettingLevel,
    ): ResponseEntity<SettingsView> = ResponseEntity.ok(settingsViewService.view(page))

    /**
     * Set, or Edit, on the key's own level; on the project's level for an organization's key, Override; on the
     * organization's level for a project's key, its default for the organization's projects.
     */
    @PutMapping("/entries/{key}")
    @PreAuthorize("hasAnyRole('MANAGER', 'PROJECT_MANAGER', 'LEAD')")
    fun put(
        @PathVariable key: String,
        @RequestParam level: SettingLevel,
        @Valid @RequestBody request: SettingEntryRequest,
    ): ResponseEntity<SettingsResponse> =
        ResponseEntity.ok(if (SettingsCatalog.isOverride(key, level)) writes.override(key, request) else writes.set(key, level, request))

    /** Save changes: every change of a page at once — saved together, or none of them (400 names the change refused). */
    @PutMapping("/entries")
    @PreAuthorize("hasAnyRole('MANAGER', 'PROJECT_MANAGER', 'LEAD')")
    fun saveAll(
        @Valid @RequestBody request: SettingBatchRequest,
    ): ResponseEntity<Void> {
        writes.saveAll(request.level, request.changes)
        return ResponseEntity.noContent().build()
    }

    /**
     * `level=PROJECT`: Reset to organization — the project's own row goes, and it follows its organization's value again.
     * `level=ORG`: the organization's default of a project's key goes — its projects without their own read the default in
     * the code. No other row is deleted here.
     */
    @DeleteMapping("/entries/{key}")
    @PreAuthorize("hasAnyRole('MANAGER', 'PROJECT_MANAGER', 'LEAD')")
    fun reset(
        @PathVariable key: String,
        @RequestParam level: SettingLevel,
    ): ResponseEntity<Void> {
        when (level) {
            SettingLevel.PROJECT -> writes.reset(key)
            SettingLevel.ORG -> writes.removeDefault(key)
            SettingLevel.PLATFORM -> throw IllegalArgumentException(
                "Only a project's own value (level=PROJECT) or an organization's default for its projects (level=ORG) is deleted here",
            )
        }
        return ResponseEntity.noContent().build()
    }
}
