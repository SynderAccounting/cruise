package com.synder.cruise.security.dto

import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/**
 * An invitation into the organization with access to the request's project alone: the organization role is MEMBER,
 * and no other project is given.
 */
data class ProjectInvitationRequest(
    @field:NotBlank(message = "Enter an email address")
    @field:Email(message = "Enter a valid email address")
    @field:Size(max = 255, message = "An address of 255 characters at most")
    val email: String,
    /** The roles the person is to hold in the project; empty for access with no role. */
    val roles: List<String> = emptyList(),
)
