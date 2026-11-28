package com.synder.cruise.security.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.security.dto.InvitationRefusalResponse
import com.synder.cruise.security.dto.InvitationSent
import com.synder.cruise.security.dto.ProjectInvitationRequest
import com.synder.cruise.security.dto.ProjectInvitationsResponse
import com.synder.cruise.security.service.InvitationRefusal
import com.synder.cruise.security.service.ProjectInvitationsService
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
 * A project's Invitations ([ProjectInvitationsService]): invitations into the organization with access to the request's
 * project alone, for the project's PROJECT_MANAGERs and the organization's MANAGERs. The organization's own Invitations tab
 * stays a MANAGER's (`/api/org/invitations`). Refusals with a reason carry its code as that tab's do: `{message, code}`, and
 * `invitationId` for INVITATION_EXISTS.
 */
@RestController
@RequestMapping("/api/project/invitations")
@PreAuthorize("hasAnyRole('MANAGER', 'PROJECT_MANAGER')")
class ProjectInvitationsController(
    private val projectInvitationsService: ProjectInvitationsService,
) {
    @GetMapping
    fun list(): ResponseEntity<ProjectInvitationsResponse> = ResponseEntity.ok(projectInvitationsService.list())

    @PostMapping
    @Audited(action = "create-invitation", module = "members")
    fun create(
        @Valid @RequestBody request: ProjectInvitationRequest,
    ): ResponseEntity<InvitationSent> = ResponseEntity.status(HttpStatus.CREATED).body(projectInvitationsService.create(request))

    @PostMapping("/{id}/resend")
    @Audited(action = "resend-invitation", module = "members")
    fun resend(
        @PathVariable id: UUID,
    ): ResponseEntity<InvitationSent> = ResponseEntity.ok(projectInvitationsService.resend(id))

    @PostMapping("/{id}/link")
    @Audited(action = "new-invitation-link", module = "members")
    fun newLink(
        @PathVariable id: UUID,
    ): ResponseEntity<InvitationSent> = ResponseEntity.ok(projectInvitationsService.newLink(id))

    @DeleteMapping("/{id}")
    @Audited(action = "revoke-invitation", module = "members")
    fun revoke(
        @PathVariable id: UUID,
    ): ResponseEntity<Void> {
        projectInvitationsService.revoke(id)
        return ResponseEntity.noContent().build()
    }

    @ExceptionHandler(InvitationRefusal::class)
    fun refused(e: InvitationRefusal): ResponseEntity<InvitationRefusalResponse> =
        ResponseEntity.status(e.status).body(InvitationRefusalResponse(e.message, e.code, e.invitationId?.toString()))
}
