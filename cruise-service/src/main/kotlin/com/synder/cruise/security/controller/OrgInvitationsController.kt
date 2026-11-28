package com.synder.cruise.security.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.security.dto.CreateInvitationRequest
import com.synder.cruise.security.dto.InvitationRefusalResponse
import com.synder.cruise.security.dto.InvitationSent
import com.synder.cruise.security.dto.InvitationsResponse
import com.synder.cruise.security.service.InvitationRefusal
import com.synder.cruise.security.service.InvitationService
import jakarta.validation.Valid
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The Members page's Invitations tab and Invite people ([InvitationService]) over the caller's organization — the
 * request's tenant names it, never the client — for its MANAGERs only: a platform admin who does not manage it is refused
 * like anyone else. Refusals with a reason carry its code: `{message, code}`, and `invitationId` for INVITATION_EXISTS.
 */
@RestController
@RequestMapping("/api/org/invitations")
@PreAuthorize("hasRole('MANAGER')")
class OrgInvitationsController(
    private val invitationService: InvitationService,
) {
    @GetMapping
    fun list(): ResponseEntity<InvitationsResponse> = ResponseEntity.ok(invitationService.list())

    @PostMapping
    @Audited(action = "create-invitation", module = "members")
    fun create(
        @Valid @RequestBody request: CreateInvitationRequest,
    ): ResponseEntity<InvitationSent> = ResponseEntity.status(HttpStatus.CREATED).body(invitationService.create(request))

    @PostMapping("/{id}/resend")
    @Audited(action = "resend-invitation", module = "members")
    fun resend(
        @PathVariable id: UUID,
    ): ResponseEntity<InvitationSent> = ResponseEntity.ok(invitationService.resend(id))

    @PostMapping("/{id}/link")
    @Audited(action = "new-invitation-link", module = "members")
    fun newLink(
        @PathVariable id: UUID,
    ): ResponseEntity<InvitationSent> = ResponseEntity.ok(invitationService.newLink(id))

    @DeleteMapping("/{id}")
    @Audited(action = "revoke-invitation", module = "members")
    fun revoke(
        @PathVariable id: UUID,
    ): ResponseEntity<Void> {
        invitationService.revoke(id)
        return ResponseEntity.noContent().build()
    }

    @ExceptionHandler(InvitationRefusal::class)
    fun refused(e: InvitationRefusal): ResponseEntity<InvitationRefusalResponse> =
        ResponseEntity.status(e.status).body(InvitationRefusalResponse(e.message, e.code, e.invitationId?.toString()))
}
