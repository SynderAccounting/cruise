package com.synder.cruise.security.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.security.dto.CloseOrganizationRequest
import com.synder.cruise.security.dto.ClosedOrganizationResponse
import com.synder.cruise.security.service.OrganizationCloseRefusal
import com.synder.cruise.security.service.OrganizationCloseService
import com.synder.cruise.shared.dto.CodedErrorResponseDto
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Organization settings → Danger zone → Close organization: one of its managers closes the organization the request runs
 * in, its name typed as the confirmation ([OrganizationCloseService.close]). Everyone goes from it, its projects are archived
 * and it never opens again.
 */
@RestController
@RequestMapping("/api/org/close")
@PreAuthorize("hasRole('MANAGER')")
class OrgCloseController(
    private val organizationCloseService: OrganizationCloseService,
) {
    @PostMapping
    @Audited(action = "close-organization", module = "organization")
    fun close(
        @RequestBody request: CloseOrganizationRequest,
    ): ClosedOrganizationResponse =
        organizationCloseService.close(request.confirm).let { ClosedOrganizationResponse(it.name, it.members, it.archived) }

    @ExceptionHandler(OrganizationCloseRefusal::class)
    fun refused(e: OrganizationCloseRefusal): ResponseEntity<CodedErrorResponseDto> =
        ResponseEntity.status(e.status).body(CodedErrorResponseDto(message = e.message, code = e.code))
}
