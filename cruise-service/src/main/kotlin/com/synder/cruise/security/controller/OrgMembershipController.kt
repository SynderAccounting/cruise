package com.synder.cruise.security.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.security.service.MembershipRefusal
import com.synder.cruise.security.service.MembershipRemovalService
import com.synder.cruise.shared.dto.CodedErrorResponseDto
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The caller's own membership of the organization the request runs in — its tenant names it. Any member may leave,
 * whatever their role ([MembershipRemovalService.leave]); their account stays, and so do their memberships of other
 * organizations: their next request runs in one of those, or as nobody. A person in no organization is refused before
 * this, by the nobody gate (403 `NOT_A_MEMBER`).
 */
@RestController
@RequestMapping("/api/org/membership")
@PreAuthorize("hasRole('USER')")
class OrgMembershipController(
    private val membershipRemovalService: MembershipRemovalService,
) {
    @DeleteMapping
    @Audited(action = "leave-organization", module = "members")
    fun leave(): ResponseEntity<Void> {
        membershipRemovalService.leave()
        return ResponseEntity.noContent().build()
    }

    @ExceptionHandler(MembershipRefusal::class)
    fun refused(e: MembershipRefusal): ResponseEntity<CodedErrorResponseDto> =
        ResponseEntity.status(e.status).body(CodedErrorResponseDto(message = e.message, code = e.code))
}
