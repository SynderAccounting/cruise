package com.synder.cruise.security.dto

import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** A manager's invitation of one address into their organization: an organization role, projects with roles. */
data class CreateInvitationRequest(
    @field:NotBlank(message = "Enter an email address")
    @field:Email(message = "Enter a valid email address")
    @field:Size(max = 255, message = "An address of 255 characters at most")
    val email: String,
    val orgRole: OrgRole = OrgRole.MEMBER,
    /** The projects the person is to have, each with its roles; empty only for a MANAGER. */
    val projects: List<ProjectGrant> = emptyList(),
)
