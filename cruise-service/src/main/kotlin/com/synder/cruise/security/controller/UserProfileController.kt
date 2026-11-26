package com.synder.cruise.security.controller

import com.synder.cruise.audit.Audited
import com.synder.cruise.security.dto.ProfileResponse
import com.synder.cruise.security.dto.UpdateProfileRequest
import com.synder.cruise.security.service.UserProfileService
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * A person's own account. Not role-gated, like the tokens endpoint beside it: the path is `/me` and the
 * principal decides whose record is read or written, so nobody can reach anybody else's. It changes no role.
 */
@RestController
@RequestMapping("/api/users/me/profile")
@PreAuthorize("isAuthenticated()")
class UserProfileController(
    private val userProfileService: UserProfileService,
) {
    @GetMapping
    fun getProfile(
        @AuthenticationPrincipal user: UserDetails,
    ): ResponseEntity<ProfileResponse> = ResponseEntity.ok(userProfileService.getProfile(user.username))

    @PutMapping
    @Audited(action = "update own profile", module = "users")
    fun updateProfile(
        @AuthenticationPrincipal user: UserDetails,
        @RequestBody request: UpdateProfileRequest,
    ): ResponseEntity<ProfileResponse> = ResponseEntity.ok(userProfileService.updateProfile(user.username, request))
}
