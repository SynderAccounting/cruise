package com.synder.cruise.security.dto

import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank

/** The first administrator of a new installation: the setup code from the portal's log, the address and the password. */
data class FirstAdminRequest(
    @field:NotBlank
    val code: String,
    @field:NotBlank @field:Email
    val email: String,
    @field:NotBlank
    val password: String,
)
