package com.synder.cruise.settings.controller

import com.synder.cruise.settings.dto.PlatformSettingBatchRequest
import com.synder.cruise.settings.dto.SettingEntryRequest
import com.synder.cruise.settings.dto.SettingsResponse
import com.synder.cruise.settings.dto.SettingsView
import com.synder.cruise.settings.dto.UpdateSettingsRequest
import com.synder.cruise.settings.service.NotAServerSetting
import com.synder.cruise.settings.service.PlatformSettingWrites
import com.synder.cruise.settings.service.SettingsViewService
import com.synder.cruise.shared.dto.CodedErrorResponseDto
import jakarta.validation.Valid
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The server's settings on the platform admin panel (`/admin/settings`): its page — the same view the
 * Server tab showed — a server setting set, several in one Save changes, and a platform row the catalog does not place
 * changed. A platform ADMIN's alone, in no organization too: the request runs as nobody, and the platform's rows are no
 * tenant's. Every write is audited in the platform's log ([PlatformSettingWrites]). An organization's key is refused here
 * (400 `NOT_A_SERVER_SETTING`); its MANAGERs set it on their own pages.
 */
@RestController
@RequestMapping("/api/admin/settings")
@PreAuthorize("hasRole('ADMIN')")
class AdminSettingsController(
    private val settingsViewService: SettingsViewService,
    private val writes: PlatformSettingWrites,
) {
    @GetMapping
    fun view(): SettingsView = settingsViewService.platformView()

    @PutMapping("/entries/{key}")
    fun put(
        @PathVariable key: String,
        @Valid @RequestBody request: SettingEntryRequest,
    ): SettingsResponse = writes.set(key, request)

    /** The panel's Save changes: several server settings in one request, all of them or none. */
    @PutMapping("/entries")
    fun saveAll(
        @Valid @RequestBody request: PlatformSettingBatchRequest,
    ): ResponseEntity<Void> {
        writes.saveAll(request.changes)
        return ResponseEntity.noContent().build()
    }

    /** A platform row the catalog does not place ("Other settings"), by its id. */
    @PutMapping("/rows/{id}")
    fun update(
        @PathVariable id: UUID,
        @Valid @RequestBody request: UpdateSettingsRequest,
    ): SettingsResponse = writes.update(id, request)

    @ExceptionHandler(NotAServerSetting::class)
    fun notAServerSetting(e: NotAServerSetting): ResponseEntity<CodedErrorResponseDto> =
        ResponseEntity.status(HttpStatus.BAD_REQUEST).body(CodedErrorResponseDto(message = e.message.orEmpty(), code = NotAServerSetting.CODE))
}
