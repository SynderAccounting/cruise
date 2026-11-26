package com.synder.cruise.security.controller

import com.synder.cruise.security.dto.LastProjectRequest
import com.synder.cruise.security.dto.RefusalResponse
import com.synder.cruise.security.service.LastProjectService
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The project a person opened last ([LastProjectService]): a tab says so whenever it opens a project. Not role-gated, like
 * the rest of `/api/users/me` — the principal decides whose record is written — and not audited: opening a project changes
 * nothing anyone else sees.
 */
@RestController
@RequestMapping("/api/users/me/last-project")
@PreAuthorize("isAuthenticated()")
class LastProjectController(
    private val lastProjectService: LastProjectService,
) {
    /** 204 once remembered; 403 with the reason's code — `NO_PROJECT_ACCESS` for a project out of reach — and nothing remembered. */
    @PutMapping
    fun remember(
        @AuthenticationPrincipal user: UserDetails,
        @RequestBody request: LastProjectRequest,
    ): ResponseEntity<RefusalResponse> {
        val refusal = lastProjectService.remember(user.username, request.projectId) ?: return ResponseEntity.noContent().build()
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(RefusalResponse(refusal.message, refusal.code))
    }
}
