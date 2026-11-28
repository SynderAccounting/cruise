package com.synder.cruise.security.controller

import com.synder.cruise.security.dto.AcceptResponse
import com.synder.cruise.security.dto.InvitationAnswerRequest
import com.synder.cruise.security.dto.InvitationPreview
import com.synder.cruise.security.dto.InvitationPreviewRequest
import com.synder.cruise.security.dto.InvitationRefusalResponse
import com.synder.cruise.security.service.InvitationAcceptanceService
import com.synder.cruise.security.service.InvitationRefusal
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.ResponseEntity
import org.springframework.security.core.Authentication
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Invitation A's endpoints ([InvitationAcceptanceService]): the card, read by the link's token — public, a token or
 * session the request carries is not looked at (`SecurityConfiguration`, `JwtAuthenticationFilter.SIGN_IN_PATHS`) — and the
 * signed-in addressee's accept and decline, which a person in no organization reaches as nobody
 * (`JwtAuthenticationFilter.NOBODY_REACHES`: these two exact requests). The token travels in the body, never in a URL. Not
 * `@Audited`: a person in no organization has no organization the aspect could file the row in, so the service writes it in
 * the invitation's. Refusals carry their reason's code: `{message, code}`.
 */
@RestController
@RequestMapping("/api/invitations")
class InvitationController(
    private val invitationAcceptanceService: InvitationAcceptanceService,
) {
    @PostMapping("/preview")
    fun preview(
        @RequestBody request: InvitationPreviewRequest,
        http: HttpServletRequest,
    ): InvitationPreview = invitationAcceptanceService.preview(request.token, http.remoteAddr)

    @PostMapping("/accept")
    fun accept(
        @RequestBody request: InvitationAnswerRequest,
        authentication: Authentication,
    ): AcceptResponse = invitationAcceptanceService.accept(authentication.name, request)

    @PostMapping("/decline")
    fun decline(
        @RequestBody request: InvitationAnswerRequest,
        authentication: Authentication,
    ): ResponseEntity<Void> {
        invitationAcceptanceService.decline(authentication.name, request)
        return ResponseEntity.noContent().build()
    }

    @ExceptionHandler(InvitationRefusal::class)
    fun refused(e: InvitationRefusal): ResponseEntity<InvitationRefusalResponse> =
        ResponseEntity.status(e.status).body(InvitationRefusalResponse(e.message, e.code, e.invitationId?.toString()))
}
