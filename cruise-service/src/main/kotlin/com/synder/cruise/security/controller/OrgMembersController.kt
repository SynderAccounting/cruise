package com.synder.cruise.security.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.security.dto.MemberResponse
import com.synder.cruise.security.dto.MembersResponse
import com.synder.cruise.security.dto.UpdateMemberRequest
import com.synder.cruise.security.service.MemberService
import com.synder.cruise.security.service.MembershipRefusal
import com.synder.cruise.security.service.MembershipRemovalService
import com.synder.cruise.shared.dto.CodedErrorResponseDto
import jakarta.validation.Valid
import java.util.UUID
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The Members page's API ([MemberService]) over the caller's organization — the request's tenant names it, never the
 * client — for its MANAGERs only: a platform admin who does not manage it is refused like anyone else.
 */
@RestController
@RequestMapping("/api/org/members")
@PreAuthorize("hasRole('MANAGER')")
class OrgMembersController(
    private val memberService: MemberService,
    private val membershipRemovalService: MembershipRemovalService,
) {
    @GetMapping
    fun list(): ResponseEntity<MembersResponse> = ResponseEntity.ok(memberService.list())

    @PatchMapping("/{userId}")
    @Audited(action = "update-member", module = "members")
    fun update(
        @PathVariable userId: UUID,
        @Valid @RequestBody request: UpdateMemberRequest,
    ): ResponseEntity<MemberResponse> = ResponseEntity.ok(memberService.update(userId, request))

    /** Takes [userId] out of the organization; their account stays ([MembershipRemovalService.remove]). */
    @DeleteMapping("/{userId}")
    @Audited(action = "remove-member", module = "members")
    fun remove(
        @PathVariable userId: UUID,
    ): ResponseEntity<Void> {
        membershipRemovalService.remove(userId)
        return ResponseEntity.noContent().build()
    }

    @ExceptionHandler(MembershipRefusal::class)
    fun refused(e: MembershipRefusal): ResponseEntity<CodedErrorResponseDto> =
        ResponseEntity.status(e.status).body(CodedErrorResponseDto(message = e.message, code = e.code))
}
