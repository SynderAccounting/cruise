package com.synder.cruise.security.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/**
 * "Choose a password", the page a confirmation link opens, as it is sent: the link's token, and the password chosen there —
 * checked by `PasswordRules` as well.
 */
data class VerifyEmailRequest(
    @field:NotBlank(message = "The link carries no token")
    @field:Size(max = 100, message = "The link's token is too long")
    val token: String,
    @field:Size(min = 12, max = 64, message = "At least 12 characters, at most 64")
    val password: String,
)
